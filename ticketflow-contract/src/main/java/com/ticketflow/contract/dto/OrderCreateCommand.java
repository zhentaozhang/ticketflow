package com.ticketflow.contract.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;

/**
 * 订单创建命令：Feign 同步创建与 Kafka 异步创建共用的字段载体。
 * <p>
 * <b>字段唯一来源</b>：字段变更只需改一处，避免 DTO / MQ / Domain 三份拷贝出现漂移
 * 和每单一次无意义的对象复制。
 */
@Data
public class OrderCreateCommand {

    @Schema(description = "流水标识id（节目服务生成，关联锁座/流水记录）")
    private Long identifierId;

    @Schema(description = "订单编号")
    @NotNull
    private Long orderNumber;

    @Schema(description = "节目表id")
    @NotNull
    private Long programId;

    @Schema(description = "节目图片介绍")
    @NotBlank
    private String programItemPicture;

    @Schema(description = "用户id")
    @NotNull
    private Long userId;

    @Schema(description = "节目标题")
    private String programTitle;

    @Schema(description = "节目地点")
    private String programPlace;

    @Schema(description = "节目演出时间")
    private Date programShowTime;

    @Schema(description = "是否允许选座")
    private Integer programPermitChooseSeat;

    @Schema(description = "配送方式")
    private String distributionMode;

    @Schema(description = "取票方式")
    private String takeTicketMode;

    @Schema(description = "订单价格")
    @NotNull
    private BigDecimal orderPrice;

    @Schema(description = "创建订单时间")
    private Date createOrderTime;

    @Schema(description = "购票人列表")
    private List<OrderTicketUserCreateDto> orderTicketUserCreateDtoList;

    @Schema(description = "订单版本")
    private Integer orderVersion;
}