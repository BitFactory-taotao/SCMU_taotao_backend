package com.bit.scmu_taotao.dto.goods;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

/** 首页与搜索共用的频道和分类筛选条件。 */
@Data
public class GoodsFilterRequestDTO {
    @Pattern(regexp = "sell|buy", message = "type参数非法")
    private String type;

    @Min(value = 1, message = "categoryId必须大于等于1")
    private Integer categoryId;
}
