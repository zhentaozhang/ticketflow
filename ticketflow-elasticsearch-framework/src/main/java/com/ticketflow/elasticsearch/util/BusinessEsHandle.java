package com.ticketflow.elasticsearch.util;

import cn.hutool.core.collection.CollectionUtil;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.ticketflow.elasticsearch.dto.EsDataQueryDto;
import com.ticketflow.elasticsearch.dto.EsDocumentMappingDto;
import com.ticketflow.page.PageVo;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.http.HttpEntity;
import org.apache.http.entity.ContentType;
import org.apache.http.nio.entity.NStringEntity;
import org.apache.http.util.EntityUtils;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.Response;
import org.elasticsearch.client.ResponseException;
import org.elasticsearch.client.RestClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import com.ticketflow.util.StringUtil;

/**
 * ES 业务操作封装（低层 RestClient + JSON DSL，非 Spring Data）。
 * 提供：索引创建/删除、文档增删改查、Bool 复合查询、分页搜索、高亮。
 * esSwitch=false 时所有操作静默跳过（调试/降级用）。
 * <p>
 * 说明：ES 8 起不再提供 org.elasticsearch:elasticsearch 核心中的 QueryBuilder/XContentBuilder，
 * 本类直接构造 JSON DSL（fastjson），只依赖 elasticsearch-rest-client 的 RestClient/Request/Response。
 */
@Slf4j
@AllArgsConstructor
public class BusinessEsHandle {

    /** 单批 bulk 大小，避免一次请求体过大。 */
    private static final int BULK_BATCH_SIZE = 500;

    private static final String NDJSON_CONTENT_TYPE = "application/x-ndjson";

    private final RestClient restClient;

    private final Boolean esSwitch;

    /**
     * 创建索引。
     * <p>
     * 返回 {@code boolean} 而不是 void：{@code consumeQuietly(execute(...))} 会把状态码与响应体
     * 一起丢掉，调用方只能"没抛异常就算成功"。mapping 被 ES 拒绝、索引名非法、副本数在单节点集群
     * 导致 yellow —— 这些都不会抛异常，但索引其实没建好。
     *
     * @return true = ES 明确 acknowledged；false = 开关关闭/参数为空/ES 未确认
     * @throws IOException ES 请求或响应解析异常
     */
    public boolean createIndex(String indexName, List<EsDocumentMappingDto> list) throws IOException {
        if (!Boolean.TRUE.equals(esSwitch)) {
            return false;
        }
        if (CollectionUtil.isEmpty(list)) {
            return false;
        }
        JSONObject properties = new JSONObject();
        for (EsDocumentMappingDto esDocumentMappingDto : list) {
            String paramName = esDocumentMappingDto.getParamName();
            String paramType = esDocumentMappingDto.getParamType();
            JSONObject field = new JSONObject();
            if ("text".equals(paramType)) {
                field.put("type", "text");
                JSONObject keyword = new JSONObject();
                keyword.put("type", "keyword");
                keyword.put("ignore_above", 256);
                JSONObject fields = new JSONObject();
                fields.put("keyword", keyword);
                field.put("fields", fields);
            } else {
                field.put("type", paramType);
            }
            properties.put(paramName, field);
        }
        JSONObject mappings = new JSONObject();
        mappings.put("properties", properties);
        JSONObject settings = new JSONObject();
        settings.put("number_of_shards", 1);
        settings.put("number_of_replicas", 1);
        JSONObject root = new JSONObject();
        root.put("mappings", mappings);
        root.put("settings", settings);

        String source = root.toJSONString();
        log.info("create index execute dsl : {}", source);
        HttpEntity entity = new NStringEntity(source, ContentType.APPLICATION_JSON);
        try {
            Response response = execute("PUT", "/" + indexName, entity);
            int statusCode = response.getStatusLine().getStatusCode();
            String body = response.getEntity() == null ? "" : EntityUtils.toString(response.getEntity());
            boolean acknowledged = body.contains("\"acknowledged\":true");
            if (statusCode / 100 != 2 || !acknowledged) {
                log.error("createIndex 未确认 indexName : {} statusCode : {} body : {}", indexName, statusCode, body);
                return false;
            }
            return true;
        } catch (Exception e) {
            // 索引已存在（resource_already_exists_exception）等 4xx 会以 ResponseException 抛出
            log.error("createIndex 失败 indexName : {}", indexName, e);
            return false;
        }
    }

    /**
     * 检查索引是否存在
     *
     * @param indexName 索引名字
     * @return boolean
     */
    public boolean checkIndex(String indexName) {
        if (!Boolean.TRUE.equals(esSwitch)) {
            return false;
        }
        try {
            String path = "/" + indexName + "/_mapping";
            Response response = execute("GET", path, null);
            boolean exists = response.getStatusLine().getStatusCode() == 200;
            consumeQuietly(response);
            return exists;
        } catch (Exception e) {
            if (e instanceof ResponseException && ((ResponseException) e).getResponse().getStatusLine().getStatusCode() == 404) {
                log.warn("index not exist ! indexName:{}", indexName);
            } else {
                log.error("checkIndex error", e);
            }
            return false;
        }
    }

    /**
     * 批量添加（Bulk API，每 500 条一批）
     *
     * @param indexName 索引名字
     * @param params    参数列表 key:字段名 value:具体值
     * @return boolean 全部批次成功返回 true
     */
    public boolean batchAdd(String indexName, List<Map<String, Object>> params) {
        if (!Boolean.TRUE.equals(esSwitch)) {
            return false;
        }
        if (CollectionUtil.isEmpty(params)) {
            return false;
        }
        boolean allSuccess = true;
        for (int i = 0; i < params.size(); i += BULK_BATCH_SIZE) {
            List<Map<String, Object>> batch = params.subList(i, Math.min(i + BULK_BATCH_SIZE, params.size()));
            if (!doBulkAdd(indexName, batch)) {
                allSuccess = false;
            }
        }
        return allSuccess;
    }

    /**
     * 解析 bulk 响应里的 item 级错误（前 10 条），用于定位"哪条、为什么"。
     */
    private void logItemErrors(String indexName, JSONObject resultJsonObject) {
        try {
            com.alibaba.fastjson.JSONArray items = resultJsonObject.getJSONArray("items");
            if (Objects.isNull(items)) {
                return;
            }
            int logged = 0;
            for (int i = 0; i < items.size() && logged < 10; i++) {
                JSONObject item = items.getJSONObject(i);
                if (Objects.isNull(item)) {
                    continue;
                }
                JSONObject action = item.getJSONObject(item.keySet().iterator().next());
                JSONObject error = Objects.isNull(action) ? null : action.getJSONObject("error");
                if (Objects.isNull(error)) {
                    continue;
                }
                log.error("bulk item 失败 indexName : {} id : {} type : {} reason : {}",
                        indexName, action.getString("_id"), error.getString("type"), error.getString("reason"));
                logged++;
            }
        } catch (Exception e) {
            log.warn("解析 bulk 错误明细失败 indexName : {}", indexName, e);
        }
    }

    private boolean doBulkAdd(String indexName, List<Map<String, Object>> batch) {
        try {
            StringBuilder bulkBody = new StringBuilder(batch.size() * 128);
            for (Map<String, Object> param : batch) {
                bulkBody.append("{\"index\":{}}\n");
                bulkBody.append(JSON.toJSONString(param)).append('\n');
            }
            String endpoint = "/" + indexName + "/_bulk";
            log.info("batchAdd dsl : {}", bulkBody);
            HttpEntity entity = new NStringEntity(bulkBody.toString(), ContentType.create(NDJSON_CONTENT_TYPE, StandardCharsets.UTF_8));
            Response response = execute("POST", endpoint, entity);
            if (response.getStatusLine().getStatusCode() != 200) {
                log.error("batchAdd http error, indexName:{}, statusCode:{}", indexName, response.getStatusLine().getStatusCode());
                return false;
            }
            String result = EntityUtils.toString(response.getEntity());
            JSONObject resultJsonObject = JSONObject.parseObject(result);
            if (Objects.nonNull(resultJsonObject) && Boolean.TRUE.equals(resultJsonObject.getBoolean("errors"))) {
                // 只判 errors 布尔等于"知道有失败但不知道失败在哪"：mapping 冲突、字段超长、
                // 单条文档过大都会走到这里，解析出前若干条明细才排得动障。
                logItemErrors(indexName, resultJsonObject);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.error("batchAdd error", e);
        }
        return false;
    }

    /**
     * 按文档 id 写入（upsert）单个文档。
     * <p>
     * {@link #batchAdd} 用的是不带 _id 的 {@code {"index":{}}}，每次调用都会追加一个新文档；
     * 用它做「节目被修改后刷新索引」会让同一个 programId 在索引里出现多份，搜索结果重复。
     * 这里显式指定 _id，同一 id 覆盖写，天然幂等。
     *
     * @param indexName 索引名
     * @param id        文档 id（节目 id）
     * @param document  文档内容
     * @return true 写入成功
     */
    public boolean indexDocument(String indexName, String id, Map<String, Object> document) {
        if (!Boolean.TRUE.equals(esSwitch)) {
            return false;
        }
        if (document == null || StringUtil.isEmpty(id)) {
            return false;
        }
        try {
            String endpoint = "/" + indexName + "/_doc/" + id;
            HttpEntity entity = new NStringEntity(JSON.toJSONString(document), ContentType.APPLICATION_JSON);
            Response response = execute("PUT", endpoint, entity);
            int statusCode = response.getStatusLine().getStatusCode();
            consumeQuietly(response);
            if (statusCode < 200 || statusCode >= 300) {
                log.error("indexDocument http error, indexName:{}, id:{}, statusCode:{}", indexName, id, statusCode);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.error("indexDocument error, indexName:{}, id:{}", indexName, id, e);
            return false;
        }
    }

    /**
     * 按文档 id 删除单个文档。文档不存在时返回 true（幂等）。
     */
    public boolean deleteDocument(String indexName, String id) {
        if (!Boolean.TRUE.equals(esSwitch)) {
            return false;
        }
        if (StringUtil.isEmpty(id)) {
            return false;
        }
        try {
            String endpoint = "/" + indexName + "/_doc/" + id;
            Response response = execute("DELETE", endpoint, null);
            int statusCode = response.getStatusLine().getStatusCode();
            consumeQuietly(response);
            return statusCode == 200 || statusCode == 404;
        } catch (Exception e) {
            log.error("deleteDocument error, indexName:{}, id:{}", indexName, id, e);
            return false;
        }
    }

    /**
     * 查询
     *
     * @param indexName          索引名字
     * @param esDataQueryDtoList 参数
     * @param clazz              返回的类型
     * @return List
     * @throws IOException ES 请求或响应解析异常
     */
    public <T> List<T> query(String indexName, List<EsDataQueryDto> esDataQueryDtoList, Class<T> clazz) throws IOException {
        List<T> list = new ArrayList<>();
        if (!Boolean.TRUE.equals(esSwitch)) {
            return list;
        }
        executeQuery(indexName, list, null, clazz, getSearchDsl(esDataQueryDtoList, null, null, null, null), null);
        return list;
    }

    /**
     * 查询(分页)
     *
     * @param indexName          索引名字
     * @param esDataQueryDtoList 参数
     * @param pageNo             页码
     * @param pageSize           页大小
     * @param clazz              返回的类型
     * @return PageVo
     * @throws IOException ES 请求或响应解析异常
     */
    public <T> PageVo<T> queryPage(String indexName, List<EsDataQueryDto> esDataQueryDtoList, Integer pageNo, Integer pageSize, Class<T> clazz) throws IOException {
        return queryPage(indexName, esDataQueryDtoList, null, null, pageNo, pageSize, clazz);
    }

    /**
     * 查询(分页)
     * <p>
     * 页码从 1 开始。pageNo/pageSize 缺失或 ≤0 时不发请求，直接返回 total=0 的空页，
     * 调用方按"无结果"渲染即可，不需要再自己做参数校验。
     *
     * @param indexName          索引名字
     * @param esDataQueryDtoList 参数
     * @param sortParam          排序字段 不排序则为空 如果进行了排序，会返回es中的排序字段sort，需要用户在返回的实体类中添加sort字段
     * @param sortOrder          升序还是降序（"asc"/"desc"），为空则降序
     * @param pageNo             页码
     * @param pageSize           页大小
     * @param clazz              返回的类型
     * @return PageVo
     * @throws IOException ES 请求或响应解析异常
     */
    public <T> PageVo<T> queryPage(String indexName, List<EsDataQueryDto> esDataQueryDtoList, String sortParam, String sortOrder, Integer pageNo, Integer pageSize, Class<T> clazz) throws IOException {
        List<T> list = new ArrayList<>();
        PageVo<T> pageVo = new PageVo<>(
                Objects.nonNull(pageNo) ? pageNo : 0L,
                Objects.nonNull(pageSize) ? pageSize : 0L,
                0L,
                list);
        if (!Boolean.TRUE.equals(esSwitch)) {
            return pageVo;
        }
        if (Objects.isNull(pageNo) || Objects.isNull(pageSize) || pageNo <= 0 || pageSize <= 0) {
            log.warn("queryPage invalid page params, indexName:{}, pageNo:{}, pageSize:{}", indexName, pageNo, pageSize);
            return pageVo;
        }
        int from = (pageNo - 1) * pageSize;
        String dsl = getSearchDsl(esDataQueryDtoList, sortParam, sortOrder, from, pageSize);
        executeQuery(indexName, list, pageVo, clazz, dsl, null);
        return pageVo;
    }

    /**
     * 由查询条件列表构造 JSON DSL（bool.must：term/match/terms/range 的 AND 组合）。
     */
    private String getSearchDsl(List<EsDataQueryDto> esDataQueryDtoList, String sortParam, String sortOrder, Integer from, Integer size) {
        JSONArray must = new JSONArray();
        if (CollectionUtil.isNotEmpty(esDataQueryDtoList)) {
            for (EsDataQueryDto esDataQueryDto : esDataQueryDtoList) {
                String paramName = esDataQueryDto.getParamName();
                Object paramValue = esDataQueryDto.getParamValue();
                Date startTime = esDataQueryDto.getStartTime();
                Date endTime = esDataQueryDto.getEndTime();
                boolean analyse = esDataQueryDto.isAnalyse();

                if (Objects.nonNull(paramValue)) {
                    if (paramValue instanceof Collection) {
                        Collection<?> collection = (Collection<?>) paramValue;
                        if (analyse) {
                            JSONArray should = new JSONArray();
                            for (Object value : collection) {
                                should.add(matchQuery(paramName, value));
                            }
                            must.add(boolQuery(null, should, null));
                        } else {
                            must.add(termsQuery(paramName, collection));
                        }
                    } else {
                        must.add(analyse ? matchQuery(paramName, paramValue) : termQuery(paramName, paramValue));
                    }
                }
                if (Objects.nonNull(startTime) || Objects.nonNull(endTime)) {
                    must.add(rangeQuery(paramName, startTime, endTime));
                }
            }
        }

        JSONObject bool = new JSONObject();
        bool.put("must", must);
        JSONObject query = new JSONObject();
        query.put("bool", bool);

        JSONObject dsl = new JSONObject();
        dsl.put("query", query);
        if (StringUtil.isNotEmpty(sortParam)) {
            JSONArray sort = new JSONArray();
            sort.add(fieldSort(sortParam, sortOrder));
            dsl.put("sort", sort);
        }
        // 显式打开精确总数：默认上限 10000，超出后 hits.total 只是个下界，分页器会算错总页数
        dsl.put("track_total_hits", true);
        if (Objects.nonNull(from)) {
            dsl.put("from", from);
        }
        if (Objects.nonNull(size)) {
            dsl.put("size", size);
        }
        return dsl.toJSONString();
    }

    /**
     * 构造 term 精确查询子句：{@code {"term": {field: value}}}。
     */
    public static JSONObject termQuery(String field, Object value) {
        JSONObject body = new JSONObject();
        body.put(field, value);
        JSONObject query = new JSONObject();
        query.put("term", body);
        return query;
    }

    /**
     * 构造 match 分词查询子句：{@code {"match": {field: value}}}。
     */
    public static JSONObject matchQuery(String field, Object value) {
        JSONObject body = new JSONObject();
        body.put(field, value);
        JSONObject query = new JSONObject();
        query.put("match", body);
        return query;
    }

    private JSONObject termsQuery(String field, Collection<?> values) {
        JSONArray array = new JSONArray();
        array.addAll(values);
        JSONObject body = new JSONObject();
        body.put(field, array);
        JSONObject query = new JSONObject();
        query.put("terms", body);
        return query;
    }

    /**
     * 构造时间范围查询子句：{@code {"range": {field: {gte, lte}}}}，
     * 边界使用 epoch 毫秒（避免日期字符串格式与 ES date 映射不兼容）。
     *
     * @param field     字段名
     * @param startTime 起始时间（含），null 表示不限
     * @param endTime   结束时间（含），null 表示不限
     */
    public static JSONObject rangeQuery(String field, Date startTime, Date endTime) {
        JSONObject bounds = new JSONObject();
        // 用 epoch 毫秒，而不是 Date 对象：fastjson 会把 Date 序列化成 "yyyy-MM-dd HH:mm:ss"，
        // ES 的 date 字段（默认 strict_date_optional_time||epoch_millis）不接受该格式，会 400。
        if (Objects.nonNull(startTime)) {
            bounds.put("gte", startTime.getTime());
        }
        if (Objects.nonNull(endTime)) {
            bounds.put("lte", endTime.getTime());
        }
        JSONObject body = new JSONObject();
        body.put(field, bounds);
        JSONObject query = new JSONObject();
        query.put("range", body);
        return query;
    }

    private JSONObject fieldSort(String field, String order) {
        JSONObject orderBody = new JSONObject();
        orderBody.put("order", "asc".equalsIgnoreCase(order) ? "asc" : "desc");
        JSONObject sort = new JSONObject();
        sort.put(field, orderBody);
        return sort;
    }

    /**
     * 组装单个 bool 子句。目前唯一调用点只传 should（must/mustNot 为 null）：
     * 包成 {@code bool{should:[...]}} 嵌进外层 must，表示"该字段上任一值命中即可"——
     * 没有 must 兄弟子句时 ES 的 minimum_should_match 默认为 1，所以必须命中一条才算通过。
     * <p>
     * 若同时传 must 和 should，注意 should 会退化成只影响打分、不参与过滤。
     */
    private JSONObject boolQuery(JSONArray must, JSONArray should, JSONArray mustNot) {
        JSONObject bool = new JSONObject();
        if (Objects.nonNull(must)) {
            bool.put("must", must);
        }
        if (Objects.nonNull(should)) {
            bool.put("should", should);
        }
        if (Objects.nonNull(mustNot)) {
            bool.put("must_not", mustNot);
        }
        JSONObject query = new JSONObject();
        query.put("bool", bool);
        return query;
    }

    /**
     * ES 查询执行核心：发送 DSL → 解析 response → 反序列化到 list/pageVo。
     * 处理 ES 7.x+ total 格式差异（hits.total 从数字变为对象）。
     * 支持 highlight 回填和高亮字段替换、sort 值提取。
     * @throws IOException ES 请求或响应解析异常
     */
    public <T> void executeQuery(String indexName, List<T> list, PageVo<T> pageVo, Class<T> clazz,
                                 String searchDsl, List<String> highLightFieldNameList) throws IOException {
        HttpEntity entity = new NStringEntity(searchDsl, ContentType.APPLICATION_JSON);
        StringBuilder endpointStringBuilder = new StringBuilder("/" + indexName);
        endpointStringBuilder.append("/_search");
        String endpoint = endpointStringBuilder.toString();
        log.info("query execute query dsl : {}", searchDsl);
        Response response = execute("POST", endpoint, entity);
        String result = EntityUtils.toString(response.getEntity());
        if (StringUtil.isEmpty(result)) {
            return;
        }
        JSONObject resultJsonObject = JSONObject.parseObject(result);
        if (Objects.isNull(resultJsonObject)) {
            return;
        }
        JSONObject hits = resultJsonObject.getJSONObject("hits");
        if (Objects.isNull(hits)) {
            return;
        }
        Long value = null;
        // ES 7.x+：hits.total 为 {value, relation} 对象
        JSONObject totalJsonObject = hits.getJSONObject("total");
        if (Objects.nonNull(totalJsonObject)) {
            value = totalJsonObject.getLong("value");
        }
        if (Objects.nonNull(pageVo) && Objects.nonNull(value)) {
            pageVo.setTotalSize(value);
        }
        JSONArray arrayData = hits.getJSONArray("hits");
        if (Objects.isNull(arrayData) || arrayData.isEmpty()) {
            return;
        }
        for (int i = 0, size = arrayData.size(); i < size; i++) {
            JSONObject data = arrayData.getJSONObject(i);
            if (Objects.isNull(data)) {
                continue;
            }
            JSONObject jsonObject = data.getJSONObject("_source");
            if (Objects.isNull(jsonObject)) {
                continue;
            }
            // searchAfter 深分页：提取 sort 值并填充到返回实体中
            JSONArray jsonArray = data.getJSONArray("sort");
            if (Objects.nonNull(jsonArray) && !jsonArray.isEmpty()) {
                Object sortValue = jsonArray.get(0);
                if (sortValue instanceof Number) {
                    jsonObject.put("sort", ((Number) sortValue).longValue());
                }
            }
            // 高亮：用高亮片段替换原始字段值
            JSONObject highlight = data.getJSONObject("highlight");
            if (Objects.nonNull(highlight) && Objects.nonNull(highLightFieldNameList)) {
                for (String highLightFieldName : highLightFieldNameList) {
                    JSONArray highLightFieldValue = highlight.getJSONArray(highLightFieldName);
                    if (Objects.isNull(highLightFieldValue) || highLightFieldValue.isEmpty()) {
                        continue;
                    }
                    jsonObject.put(highLightFieldName, highLightFieldValue.get(0));
                }
            }
            list.add(JSONObject.parseObject(jsonObject.toJSONString(), clazz));
        }
    }

    /**
     * 发送 REST 请求到 ES，统一 Request 构建逻辑。
     */
    private Response execute(String method, String path, HttpEntity entity) throws IOException {
        Request request = new Request(method, path);
        if (Objects.nonNull(entity)) {
            request.setEntity(entity);
        }
        return restClient.performRequest(request);
    }

    /**
     * 释放低层 RestClient 的响应实体。
     * <p>
     * RestClient 的连接在实体被消费/关闭前不会归还连接池：只读状态码而不消费实体的调用
     * 会逐个泄漏连接，累计后连接池耗尽。仅读状态码的调用一律在读完状态后调用本方法。
     */
    private void consumeQuietly(Response response) {
        if (Objects.isNull(response)) {
            return;
        }
        EntityUtils.consumeQuietly(response.getEntity());
    }
}