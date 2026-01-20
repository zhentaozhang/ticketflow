package com.ticketflow.bootstrap;

import com.ticketflow.search.ProgramDocumentParamName;

import com.ticketflow.base.BusinessThreadPool;
import com.ticketflow.core.SpringUtil;
import com.ticketflow.elasticsearch.dto.EsDocumentMappingDto;
import com.ticketflow.entity.TicketCategoryAggregate;
import com.ticketflow.initialize.StartupTask;
import com.ticketflow.service.ProgramService;
import com.ticketflow.elasticsearch.util.BusinessEsHandle;
import com.ticketflow.vo.ProgramVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 节目ES索引初始化。启动时将数据库中的节目数据全量同步到Elasticsearch索引。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProgramElasticsearchInitData implements StartupTask {

    private final BusinessEsHandle businessEsHandle;
    private final ProgramService programService;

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
        BusinessThreadPool.execute(() -> {
            try {
                initElasticsearchData();
            } catch (Exception e) {
                log.error("ES data init error", e);
            }
        });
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
        // 索引已存在说明之前已全量同步过；节目数据是静态种子，启动不再重复 upsert 全量文档。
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
            // 将 ProgramVo 字段映射为 ES document 的 flat map（20+ 字段）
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
            // MIN_PRICE/MAX_PRICE 来自 TicketCategory 聚合查询（非 ProgramVo 直接字段）
            map.put(ProgramDocumentParamName.MIN_PRICE,
                    Optional.ofNullable(ticketCategoryMap.get(programVo.getId()))
                            .map(TicketCategoryAggregate::getMinPrice).orElse(null));
            map.put(ProgramDocumentParamName.MAX_PRICE,
                    Optional.ofNullable(ticketCategoryMap.get(programVo.getId()))
                            .map(TicketCategoryAggregate::getMaxPrice).orElse(null));
            programDocList.add(map);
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
            businessEsHandle.createIndex(indexName, getEsMapping());
            return true;
        } catch (Exception e) {
            log.error("createIndex error", e);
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