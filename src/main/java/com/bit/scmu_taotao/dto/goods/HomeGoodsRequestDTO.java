package com.bit.scmu_taotao.dto.goods;

import lombok.Data;
import lombok.EqualsAndHashCode;

/** 首页允许分页参数越界，由服务层按首页规则回退或封顶。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class HomeGoodsRequestDTO extends GoodsFilterRequestDTO {
    private String tab;
    private String category;
    private Integer page = 1;
    private Integer size = 10;
}
