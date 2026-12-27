package com.ticketflow.program.search;

import com.ticketflow.core.SpringUtil;
import com.ticketflow.elasticsearch.util.BusinessEsHandle;
import com.ticketflow.program.entity.TicketCategoryAggregate;
import com.ticketflow.program.service.program.ProgramService;
import com.ticketflow.program.vo.ProgramVo;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 单个节目的 ES 索引维护。
 * <p>
 * 为什么需要它：ES 索引只在启动时由 {@link com.ticketflow.program.bootstrap.ProgramElasticsearchInitData}
 * 全量灌一次，且索引已存在就跳过。于是管理端新建/修改/下架的节目在 ES 里永远是缺失或过期的，
 * 搜索页看不到、搜索词也搜不到，只有手工删索引重启才能恢复。
 * <p>
 * 这里提供按节目粒度的增量写：新增/修改后 upsert 一条，下架或删除后移除一条。
 * 文档 id 显式指定为 programId，重复调用是覆盖而不是追加。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SearchIndexService {

    private final BusinessEsHandle businessEsHandle;
    private final ProgramService programService;
    private final RedisCache redisCache;
    private final MeterRegistry meterRegistry;

    /** 待补偿记录的保留时长：与日志窗口对齐，足够人工发现并处理。 */
    private static final long RETRY_RETAIN_HOURS = 24L;

    /**
     * 把单个节目写入/刷新到 ES 索引。
     * <p>
     * 节目还在但已下架（programStatus=0）时删除文档：搜索只应该召回在售节目。
     * 任何异常都只记日志——索引是派生数据，写失败不能让管理端的 DB 写入跟着回滚。
     *
     * @param programId 节目 id
     */
    public boolean indexProgram(Long programId) {
        if (programId == null) {
            return true;
        }
        try {
            ProgramVo programVo = programService.getDetailFromDb(programId);
            if (!isOnSale(programVo)) {
                return deleteProgram(programId);
            }
            Map<Long, TicketCategoryAggregate> priceMap = programService.selectTicketCategoryMap(List.of(programId));
            Map<String, Object> document = buildDocument(programVo, priceMap.get(programId));
            boolean ok = businessEsHandle.indexDocument(indexName(), String.valueOf(programId), document);
            if (ok) {
                log.info("节目 ES 索引已刷新 programId : {}", programId);
                clearPendingRetry(programId);
            } else {
                // 写失败必须有出口：ES 写失败若只记日志，管理端改了节目、DB 成功、ES 静默失败，
                // 搜索页会一直展示旧数据，直到下次全量重建（而全量重建在索引已存在时也不会跑）。
                log.error("节目 ES 索引写入失败，已登记待补偿 programId : {}", programId);
                markPendingRetry(programId);
                BusinessMetrics.increment(meterRegistry, Metrics.ES_INDEX_WRITE_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_ERROR);
            }
            return ok;
        } catch (Exception e) {
            log.error("刷新节目 ES 索引失败，已登记待补偿 programId : {}", programId, e);
            markPendingRetry(programId);
            BusinessMetrics.increment(meterRegistry, Metrics.ES_INDEX_WRITE_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_ERROR);
            return false;
        }
    }

    /**
     * 登记"待补偿的节目 id"，由定时任务重试写入。
     * <p>
     * 用 Redis Hash 而不是内存集合：索引写失败通常伴随进程/网络异常，
     * 内存集合会随重启一起丢，而这条记录是唯一的补偿线索。
     */
    private void markPendingRetry(Long programId) {
        try {
            redisCache.putHash(
                    RedisKeyBuild.createRedisKey(RedisKeyManage.ES_INDEX_RETRY),
                    String.valueOf(programId), "1", RETRY_RETAIN_HOURS, java.util.concurrent.TimeUnit.HOURS);
        } catch (Exception e) {
            log.error("登记 ES 索引待补偿失败，需人工重建 programId : {}", programId, e);
        }
    }

    /**
     * 成功写入/删除后清掉补偿标记，避免同一节目被反复重试。
     */
    private void clearPendingRetry(Long programId) {
        try {
            redisCache.delForHash(RedisKeyBuild.createRedisKey(RedisKeyManage.ES_INDEX_RETRY),
                    String.valueOf(programId));
        } catch (Exception e) {
            log.warn("清理 ES 索引待补偿标记失败 programId : {}", programId, e);
        }
    }

    /**
     * 从 ES 索引中移除单个节目。节目不存在/已删除时调用。
     */
    public boolean deleteProgram(Long programId) {
        if (programId == null) {
            return true;
        }
        try {
            boolean ok = businessEsHandle.deleteDocument(indexName(), String.valueOf(programId));
            if (!ok) {
                log.error("删除节目 ES 文档失败，已登记待补偿 programId : {}", programId);
                markPendingRetry(programId);
                BusinessMetrics.increment(meterRegistry, Metrics.ES_INDEX_WRITE_TOTAL,
                        Metrics.RESULT, Metrics.RESULT_ERROR);
                return false;
            }
            clearPendingRetry(programId);
            return true;
        } catch (Exception e) {
            log.error("删除节目 ES 文档失败，已登记待补偿 programId : {}", programId, e);
            markPendingRetry(programId);
            BusinessMetrics.increment(meterRegistry, Metrics.ES_INDEX_WRITE_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_ERROR);
            return false;
        }
    }

    /**
     * 把 ProgramVo 映射成 ES 文档（flat map）。
     * <p>
     * 启动全量同步与增量刷新共用这一份映射，避免两处字段漂移——新增字段只改一边，
     * 搜索页就会出现「重启后有的字段、运行期更新的没有」这种不一致。
     *
     * @param programVo  节目详情
     * @param aggregate  票档价格聚合（可为 null）
     * @return ES 文档字段
     */
    public Map<String, Object> buildDocument(ProgramVo programVo, TicketCategoryAggregate aggregate) {
        Map<String, Object> map = new HashMap<>(32);
        map.put(ProgramDocumentParamName.ID, programVo.getId());
        map.put(ProgramDocumentParamName.PROGRAM_GROUP_ID, programVo.getProgramGroupId());
        map.put(ProgramDocumentParamName.PRIME, programVo.getPrime());
        map.put(ProgramDocumentParamName.TITLE, programVo.getTitle());
        map.put(ProgramDocumentParamName.ACTOR, programVo.getActor());
        map.put(ProgramDocumentParamName.PLACE, programVo.getPlace());
        map.put(ProgramDocumentParamName.ITEM_PICTURE, programVo.getItemPicture());
        map.put(ProgramDocumentParamName.AREA_ID, programVo.getAreaId());
        map.put(ProgramDocumentParamName.AREA_NAME, programVo.getAreaName());
        map.put(ProgramDocumentParamName.PROGRAM_CATEGORY_ID, programVo.getProgramCategoryId());
        map.put(ProgramDocumentParamName.PROGRAM_CATEGORY_NAME, programVo.getProgramCategoryName());
        map.put(ProgramDocumentParamName.PARENT_PROGRAM_CATEGORY_ID, programVo.getParentProgramCategoryId());
        map.put(ProgramDocumentParamName.PARENT_PROGRAM_CATEGORY_NAME, programVo.getParentProgramCategoryName());
        map.put(ProgramDocumentParamName.HIGH_HEAT, programVo.getHighHeat());
        map.put(ProgramDocumentParamName.ISSUE_TIME, programVo.getIssueTime());
        map.put(ProgramDocumentParamName.SHOW_TIME, programVo.getShowTime());
        map.put(ProgramDocumentParamName.SHOW_DAY_TIME, programVo.getShowDayTime());
        map.put(ProgramDocumentParamName.SHOW_WEEK_TIME, programVo.getShowWeekTime());
        map.put(ProgramDocumentParamName.MIN_PRICE,
                Optional.ofNullable(aggregate).map(TicketCategoryAggregate::getMinPrice).orElse(null));
        map.put(ProgramDocumentParamName.MAX_PRICE,
                Optional.ofNullable(aggregate).map(TicketCategoryAggregate::getMaxPrice).orElse(null));
        return map;
    }

    /**
     * 当前环境的 ES 索引名（环境前缀 + 索引名常量）。
     *
     * @return ES 索引名
     */
    public String indexName() {
        return SpringUtil.getPrefixDistinctionName() + "-" + ProgramDocumentParamName.INDEX_NAME;
    }

    /**
     * 只有上架（programStatus=1）的节目才进搜索索引。
     */
    private boolean isOnSale(ProgramVo programVo) {
        return programVo != null && Integer.valueOf(1).equals(programVo.getProgramStatus());
    }
}
