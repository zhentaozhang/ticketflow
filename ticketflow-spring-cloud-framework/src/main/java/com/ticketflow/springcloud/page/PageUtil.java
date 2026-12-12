package com.ticketflow.springcloud.page;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticketflow.page.BasePageDto;
import com.ticketflow.page.PageVo;

import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 通用分页转换工具。
 * 将 MyBatis-Plus IPage 转换为标准 PageVo 返回给前端
 */
public class PageUtil {

    /** 单页最大条数：与 ProgramRecordTaskService 已采用的口径一致。 */
    private static final int MAX_PAGE_SIZE = 200;

    /**
     * 组装分页参数
     */
    public static <T> IPage<T> getPageParams(BasePageDto basePageDto) {
        return getPageParams(basePageDto.getPageNumber(), basePageDto.getPageSize());
    }

    /**
     * 组装分页参数
     */
    /**
     * 组装分页参数（带硬上限）。
     * <p>
     * 以前原样透传客户端传入的 pageNumber/pageSize，且分页插件也没设 maxLimit ——
     * 客户端一个 {@code pageSize=100000} 就是一次全表拉取。这里统一夹到 [1, 200]。
     */
    public static <T> IPage<T> getPageParams(int pageNumber, int pageSize) {
        int safeSize = Math.min(Math.max(pageSize, 1), MAX_PAGE_SIZE);
        int safeNumber = Math.max(pageNumber, 1);
        return new Page<>(safeNumber, safeSize);
    }

    /**
     * 转换分页对象
     *
     * @param iPage    IPage类型的分页对象
     * @param function 分页中的数据加工接口
     * @param <OLD>    旧数据实体类型
     * @param <NEW>    新数据实体类型
     */
    public static <OLD, NEW> PageVo<NEW> convertPage(IPage<OLD> iPage, Function<? super OLD, ? extends NEW> function) {
        return new PageVo<>(iPage.getCurrent(),
                iPage.getSize(),
                iPage.getTotal(),
                iPage.getRecords().stream().map(function).collect(Collectors.toList()));
    }
}