package com.ticketflow.program.vo;

import com.ticketflow.contract.vo.ProgramGroupVo;
import com.ticketflow.contract.vo.TicketCategoryVo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.Date;
import java.util.List;

/**
 * 节目详情VO。节目的完整详细信息，包括场次、座位、票档、图片等。
 */
@Data
@Schema(description = "节目")
public class ProgramVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;
    
    @Schema(description = "主键id")
    private Long id;
    
    @Schema(description = "节目分组id")
    private Long programGroupId;
    
    @Schema(description = "当属于同一个节目分组时 是否为主要节目 0:否 1:是")
    private Integer prime;
    
    @Schema(description = "节目分组")
    private ProgramGroupVo programGroupVo;
    
    @Schema(description = "标题")
    private String title;
    
    @Schema(description = "艺人")
    private String actor;
    
    @Schema(description = "地点")
    private String place;
    
    @Schema(description = "图片介绍")
    private String itemPicture;
    
    @Schema(description = "预售 1:是 0:否")
    private Integer preSell;
    
    @Schema(description = "预售说明")
    private String preSellInstruction;
    
    @Schema(description = "重要通知")
    private String importantNotice;
    
    @Schema(description = "区域id")
    private Long areaId;

    @Schema(description = "区域名字")
    private String areaName;
    
    @Schema(description = "节目类型表id")
    private Long programCategoryId;
    
    @Schema(description = "节目类型表名字")
    private String programCategoryName;
    
    @Schema(description = "父节目类型表id")
    private Long parentProgramCategoryId;
    
    @Schema(description = "父节目类型名字")
    private String parentProgramCategoryName;
    
    @Schema(description = "项目详情")
    private String detail;
    
    @Schema(description = "每笔订单最多购买数量")
    private Integer perOrderLimitPurchaseCount;
    
    @Schema(description = "每个账号最多购买数量")
    private Integer perAccountLimitPurchaseCount;
    
    @Schema(description = "退票/换票规则")
    private String refundTicketRule;
    
    @Schema(description = "配送信息说明")
    private String deliveryInstruction;
    
    @Schema(description = "入场规则")
    private String entryRule;
    
    @Schema(description = "儿童购票")
    private String childPurchase;
    
    @Schema(description = "发票说明")
    private String invoiceSpecification;
    
    @Schema(description = "实名购票规则")
    private String realTicketPurchaseRule;
    
    @Schema(description = "异常排单说明")
    private String abnormalOrderDescription;
    
    @Schema(description = "温馨提示")
    private String kindReminder;
    
    @Schema(description = "演出时长")
    private String performanceDuration;
    
    @Schema(description = "入场时间")
    private String entryTime;
    
    @Schema(description = "最低演出曲目")
    private Integer minPerformanceCount;
    
    @Schema(description = "主要演员")
    private String mainActor;

    @Schema(description = "最低演出时长")
    private String minPerformanceDuration;
    
    @Schema(description = "禁止携带物品")
    private String prohibitedItem;
    
    @Schema(description = "寄存说明")
    private String depositSpecification;
    
    @Schema(description = "初始开售时全场可售门票总张数")
    private Long totalCount;
    
    @Schema(description = "是否允许退款  0:不支持退 1:条件退 2:全部退")
    private Integer permitRefund;
    
    @Schema(description = "退款说明")
    private String refundExplain;
    
    @Schema(description = "实名制购票和入场 1:是 0:否")
    private Integer relNameTicketEntrance;
    
    @Schema(description = "实名制购票和入场说明")
    private String relNameTicketEntranceExplain;
    
    @Schema(description = "是否允许选座 1:允许选座 0:不允许选座")
    private Integer permitChooseSeat;
    
    @Schema(description = "选座说明")
    private String chooseSeatExplain;

    @Schema(description = "电子票/快递票 0:都没有 1:电子票 2:快递票")
    private Integer electronicDeliveryTicket;
    
    @Schema(description = "电子票说明")
    private String electronicDeliveryTicketExplain;
    
    @Schema(description = "电子发票 1:是 0:不是")
    private Integer electronicInvoice;
    
    @Schema(description = "电子发票说明")
    private String electronicInvoiceExplain;

    @Schema(description = "高热度节目 0:否 1:是")
    private Integer highHeat;
    
    @Schema(description = "节目状态 1:上架 0:下架")
    private Integer programStatus;
    
    @Schema(description = "上架发行时间")
    private Date issueTime;
    
    /**
     * 业务字段
     */
    @Schema(description = "演出时间")
    private Date showTime;
    
    @Schema(description = "演出时间(精确到天)")
    private Date showDayTime;
    
    @Schema(description = "演出时间所在的星期")
    private String showWeekTime;
    
    @Schema(description = "节目票档")
    private List<TicketCategoryVo> ticketCategoryVoList;
}
