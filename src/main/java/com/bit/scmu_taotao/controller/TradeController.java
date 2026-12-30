package com.bit.scmu_taotao.controller;

import com.bit.scmu_taotao.dto.trade.TradeRequest;
import com.bit.scmu_taotao.service.TradeService;
import com.bit.scmu_taotao.service.TradeService.Action;
import com.bit.scmu_taotao.util.UserContext;
import com.bit.scmu_taotao.util.common.Result;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@Validated
@RestController
@RequestMapping("/trade")
public class TradeController {
    @Autowired
    private TradeService tradeService;

    @GetMapping
    public Result list(@RequestParam(defaultValue = "all") String tab,
                       @RequestParam(defaultValue = "1") @Min(1) int page,
                       @RequestParam(defaultValue = "10") @Min(1) int size) {
        return tradeService.listTrades(UserContext.getUserId(), tab, page, Math.min(size, 50));
    }

    @GetMapping("/{tradeId}")
    public Result detail(@PathVariable @Min(1) Long tradeId) {
        return tradeService.tradeDetail(UserContext.getUserId(), tradeId);
    }

    @PostMapping
    public Result initiateTrade(@Valid @RequestBody TradeRequest request) {
        return tradeService.initiateTrade(request.goodsId(), UserContext.getUserId());
    }

    @PostMapping("/{tradeId}/withdraw")
    public Result withdraw(@PathVariable @Min(1) Long tradeId) {
        return tradeService.changeTrade(tradeId, Action.WITHDRAW, UserContext.getUserId());
    }

    @PostMapping("/{tradeId}/reject")
    public Result reject(@PathVariable @Min(1) Long tradeId) {
        return tradeService.changeTrade(tradeId, Action.REJECT, UserContext.getUserId());
    }

    @PostMapping("/{tradeId}/accept")
    public Result accept(@PathVariable @Min(1) Long tradeId) {
        return tradeService.changeTrade(tradeId, Action.ACCEPT, UserContext.getUserId());
    }

    @PostMapping("/{tradeId}/cancel")
    public Result cancel(@PathVariable @Min(1) Long tradeId) {
        return tradeService.changeTrade(tradeId, Action.CANCEL, UserContext.getUserId());
    }

    @PostMapping("/{tradeId}/complete")
    public Result complete(@PathVariable @Min(1) Long tradeId) {
        return tradeService.changeTrade(tradeId, Action.COMPLETE, UserContext.getUserId());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public Result invalidNumber() {
        return Result.fail(400, "交易 ID 和分页参数必须为正整数");
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public Result conflict() {
        return Result.fail(409, "交易状态已变化，请刷新后重试");
    }
}
