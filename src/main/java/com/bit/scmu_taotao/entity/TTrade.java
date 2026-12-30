package com.bit.scmu_taotao.entity;

import com.baomidou.mybatisplus.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

/**
 * 交易记录表
 * @TableName t_trade
 */
@TableName(value ="t_trade")
@Data
public class TTrade {
    /**
     * 交易主键
     */
    @TableId(type = IdType.AUTO)
    private Long tradeId;

    /**
     * 商品 ID
     */
    private Long goodsId;

    /**
     * 卖家 ID
     */
    private String sellerId;

    /**
     * 买家 ID
     */
    private String buyerId;

    /**
     * 申请时的标价或求购参考预算
     */
    private BigDecimal tradePrice;

    /**
     * 约定交易点
     */
    private String tradePlace;

    private TradeStatus tradeStatus;
    private Integer goodsTypeSnapshot;

    public boolean buyRequest() {
        return Integer.valueOf(2).equals(goodsTypeSnapshot);
    }

    public String type() {
        return buyRequest() ? "buy" : "sell";
    }

    public String applicantId() {
        return buyRequest() ? sellerId : buyerId;
    }

    public String publisherId() {
        return buyRequest() ? buyerId : sellerId;
    }

    private LocalDateTime expireTime;
    private LocalDateTime acceptTime;
    private LocalDateTime cancelTime;
    private String cancelUserId;
    private String cancelType;
    private String cancelReason;
    private String goodsNameSnapshot;
    private String goodsNoteSnapshot;
    private String goodsImageSnapshot;
    private Long chatId;

    /**
     * 完成时间
     */
    private LocalDateTime tradeTime;

    /**
     * 发起时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    /**
     * 更新时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    /**
     * 软删除
     */
    private Integer isDelete;
}
