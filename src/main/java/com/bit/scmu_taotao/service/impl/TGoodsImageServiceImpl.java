package com.bit.scmu_taotao.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.bit.scmu_taotao.entity.TGoodsImage;
import com.bit.scmu_taotao.service.TGoodsImageService;
import com.bit.scmu_taotao.mapper.TGoodsImageMapper;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
* @author 35314
* @description 针对表【t_goods_image(商品图片关联表)】的数据库操作Service实现
* @createDate 2026-03-14 18:49:38
*/
@Service
public class TGoodsImageServiceImpl extends ServiceImpl<TGoodsImageMapper, TGoodsImage>
    implements TGoodsImageService{
    @Override
    public List<String> getGoodsImageUrls(Long goodsId) {
        // 调用mapper方法查询商品图片列表
        List<TGoodsImage> goodsImages = baseMapper.selectByGoodsId(goodsId.intValue());
        // 提取图片URL到新列表
        return goodsImages.stream()
                .map(TGoodsImage::getImageUrl)
                .collect(java.util.stream.Collectors.toList());
    }

    @Override
    public String getMainImageUrl(Long goodsId) {
        return goodsId == null ? "" : getMainImageUrls(List.of(goodsId)).getOrDefault(goodsId, "");
    }

    /** 单条与批量共用主图规则，同一排序值下取最早的图片。 */
    @Override
    public Map<Long, String> getMainImageUrls(Collection<Long> goodsIds) {
        if (goodsIds.isEmpty()) {
            return Map.of();
        }
        List<TGoodsImage> images = lambdaQuery()
                .select(TGoodsImage::getGoodsId, TGoodsImage::getImageUrl)
                .in(TGoodsImage::getGoodsId, goodsIds)
                .orderByAsc(TGoodsImage::getSort).orderByAsc(TGoodsImage::getImageId)
                .list();
        Map<Long, String> urls = new HashMap<>();
        for (TGoodsImage image : images) {
            urls.putIfAbsent(image.getGoodsId(), image.getImageUrl() == null ? "" : image.getImageUrl());
        }
        return urls;
    }
}




