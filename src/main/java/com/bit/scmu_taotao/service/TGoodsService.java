package com.bit.scmu_taotao.service;

import com.bit.scmu_taotao.dto.goods.HomeGoodsRequestDTO;
import com.bit.scmu_taotao.dto.goods.SearchRequestDTO;
import com.bit.scmu_taotao.entity.TGoods;
import com.baomidou.mybatisplus.extension.service.IService;
import com.bit.scmu_taotao.util.common.Result;

import java.util.List;

/**
 * @author 35314
 * @description 针对表【t_goods(商品信息表)】的数据库操作Service
 * @createDate 2026-03-14 18:49:38
 */
public interface TGoodsService extends IService<TGoods> {
    /**
     * 根据商品ID获取商品图片URL列表
     *
     * @param goodsId 商品ID
     * @return 图片URL列表
     */
    List<String> getGoodsImageUrls(int goodsId);

    /**
     * 根据商品ID获取商品详情
     *
     * @param goodsId 商品ID
     * @return 商品详情
     */
    TGoods getGoodsById(int goodsId);

    Result getGoodsCategories();

    Result getHomeGoodsList(HomeGoodsRequestDTO query);

    Result searchHomeGoods(SearchRequestDTO query);

    Result getAuditGoodsList(Integer auditStatus, String category, String keyword, Integer page, Integer size);

    Result getAuditGoodsDetail(Long goodsId);

    Result approveAuditGoods(List<Long> goodsIds);

    Result rejectAuditGoods(List<Long> goodsIds, String reason);

    Result publishGoods(com.bit.scmu_taotao.dto.goods.GoodsRequestDTO request);

    Result saveDraft(com.bit.scmu_taotao.dto.goods.GoodsRequestDTO request);

    Result getDraftList();

    Result getDraftDetail(String draftId);

    Result deleteDraft(String draftId);
}
