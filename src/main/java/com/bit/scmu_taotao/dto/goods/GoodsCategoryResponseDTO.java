package com.bit.scmu_taotao.dto.goods;

/** 分类栏与更多分类共用的展示信息。 */
public record GoodsCategoryResponseDTO(Integer categoryId, String categoryName, boolean showOnHome) {
}
