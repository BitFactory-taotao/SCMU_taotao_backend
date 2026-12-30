package com.bit.scmu_taotao.mapper;

import com.bit.scmu_taotao.entity.TTrade;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;

/**
* @author 35314
* @description 针对表【t_trade(交易记录表)】的数据库操作Mapper
* @createDate 2026-03-14 18:49:38
* @Entity com.bit.scmu_taotao.entity.TTrade
*/
public interface TTradeMapper extends BaseMapper<TTrade> {

    // 只定位商品，后续在商品行锁内重新读取交易状态。
    @Select("SELECT goods_id FROM t_trade WHERE trade_id = #{tradeId} AND is_delete = 0")
    Long findGoodsId(@Param("tradeId") Long tradeId);

}




