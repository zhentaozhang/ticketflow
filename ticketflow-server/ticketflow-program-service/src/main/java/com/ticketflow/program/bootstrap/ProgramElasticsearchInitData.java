package com.ticketflow.program.bootstrap;

import com.ticketflow.program.entity.TicketCategoryAggregate;
import com.ticketflow.program.search.ProgramDocumentParamName;
import com.ticketflow.program.search.ProgramSearchIndexService;

import com.ticketflow.base.BusinessThreadPool;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.observability.BusinessMetrics;
import com.ticketflow.observability.Metrics;
import com.ticketflow.elasticsearch.dto.EsDocumentMappingDto;
import com.ticketflow.initialize.StartupTask;
import com.ticketflow.program.service.program.ProgramService;
import com.ticketflow.elasticsearch.util.BusinessEsHandle;
import com.ticketflow.program.vo.ProgramVo;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 节目ES索引初始化。启动时将数据库中的节目数据全量同步到Elasticsearch索引。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProgramElasticsearchInitData implements StartupTask {

    private final BusinessEsHandle businessEsHandle;
    private final ProgramService programService;
    private final ProgramSearchIndexService programSearchIndexService;
    private final MeterRegistry meterRegistry;

    /**
     * 执行优先级
     *
     * @return 3（在 ProgramCategoryInitData 之后执行）
     */
    @Override
    public int order() {
        return 3;
    }

    /**
     * 异步执行 ES 索引初始化
     */
    @Override
    public void init() {
        if (businessEsHandle == null) {
            log.warn("ES not configured, skip ES data initialization");
            return;
        }
        try {
            BusinessThreadPool.execute(() -> {
                try {
                    initElasticsearchData();
                } catch (Exception e) {
                    log.error("ES data init error", e);
                    BusinessMetrics.increment(meterRegistry, Metrics.ES_INDEX_INIT_TOTAL,
                            Metrics.RESULT, Metrics.RESULT_ERROR);
                }
            });
        } catch (RuntimeException rejected) {
            // 线程池饱和时初始化不会发生：必须显式告警，否则表现为"启动成功、搜索静默退化"
            log.error("业务线程池饱和，ES 索引初始化被跳过（搜索会退化到 DB）", rejected);
            BusinessMetrics.increment(meterRegistry, Metrics.ES_INDEX_INIT_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SKIPPED);
        }
    }

    /**
     * 全量同步节目数据到 Elasticsearch
     * 1. 删除旧索引 + 创建新索引
     * 2. 从数据库加载所有节目信息
     * 3. 预加载票档价格聚合（min/max）
     * 4. 逐条写入 ES document
     */
    public void initElasticsearchData() {
        String indexName = SpringUtil.getPrefixDistinctionName() + "-" + ProgramDocumentParamName.INDEX_NAME;
        // 索引已存在说明已完成全量同步；节目数据是静态种子，启动不重复 upsert 全量文档。
        if (businessEsHandle.checkIndex(indexName)) {
            log.info("ES 索引 {} 已存在，跳过启动全量同步", indexName);
            return;
        }
        if (!indexAdd()) {
            return;
        }
        List<Long> allProgramIdList = programService.getAllProgramIdList();
        // 预加载所有票档价格聚合数据（MIN/MAX price），避免逐条查询
        Map<Long, TicketCategoryAggregate> ticketCategoryMap = programService.selectTicketCategoryMap(allProgramIdList);

        List<Map<String, Object>> programDocList = new ArrayList<>(allProgramIdList.size());
        for (Long programId : allProgramIdList) {
            ProgramVo programVo = programService.getDetailFromDb(programId);
            // 字段映射与增量刷新（ProgramSearchIndexService）共用一份，避免两处漂移
            programDocList.add(programSearchIndexService.buildDocument(
                    programVo, ticketCategoryMap.get(programVo.getId())));
        }
        // 批量写入（Bulk API 每 500 条一批）
        businessEsHandle.batchAdd(SpringUtil.getPrefixDistinctionName() + "-" +
                ProgramDocumentParamName.INDEX_NAME, programDocList);
    }

    /**
     * 确保 ES 索引存在（不存在时才创建，含 mapping）
     *
     * @return true 索引可用，false 创建失败
     */
    public boolean indexAdd() {
        String indexName = SpringUtil.getPrefixDistinctionName() + "-" + ProgramDocumentParamName.INDEX_NAME;
        // 只在索引不存在时创建：多实例启动不能再互相删除共享索引，避免搜索出现空窗。
        if (businessEsHandle.checkIndex(indexName)) {
            return true;
        }
        try {
            if (!businessEsHandle.createIndex(indexName, getEsMapping())) {
                log.error("ES 索引创建未被确认（mapping 可能被拒或索引名非法）indexName : {}", indexName);
                return false;
            }
            BusinessMetrics.increment(meterRegistry, Metrics.ES_INDEX_INIT_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_SUCCESS);
            return true;
        } catch (Exception e) {
            log.error("createIndex error", e);
            BusinessMetrics.increment(meterRegistry, Metrics.ES_INDEX_INIT_TOTAL,
                    Metrics.RESULT, Metrics.RESULT_ERROR);
        }
        return false;
    }

    /**
     * 定义节目 ES 文档字段映射
     *
     * @return 字段映射列表（字段名 → ES 数据类型）
     */
    public List<EsDocumentMappingDto> getEsMapping() {
        List<EsDocumentMappingDto> list = new ArrayList<>();

        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.ID, "long"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.PROGRAM_GROUP_ID, "integer"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.PRIME, "long"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.TITLE, "text"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.ACTOR, "text"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.PLACE, "text"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.ITEM_PICTURE, "text"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.AREA_ID, "long"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.AREA_NAME, "text"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.PROGRAM_CATEGORY_ID, "long"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.PROGRAM_CATEGORY_NAME, "text"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.PARENT_PROGRAM_CATEGORY_ID, "long"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.PARENT_PROGRAM_CATEGORY_NAME, "text"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.HIGH_HEAT, "integer"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.ISSUE_TIME, "date"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.SHOW_TIME, "date"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.SHOW_DAY_TIME, "date"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.SHOW_WEEK_TIME, "text"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.MIN_PRICE, "integer"));
        list.add(new EsDocumentMappingDto(ProgramDocumentParamName.MAX_PRICE, "integer"));

        return list;
    }
}