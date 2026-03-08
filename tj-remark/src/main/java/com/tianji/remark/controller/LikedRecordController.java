package com.tianji.remark.controller;


import com.tianji.remark.domain.dto.LikeRecordFormDTO;
import com.tianji.remark.service.ILikedRecordService;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Set;

/**
 * <p>
 * 点赞记录表 前端控制器
 * </p>
 *
 * @author kdm
 * @since 2025-09-24
 */
@Api(tags = "点赞相关接口")
@RestController
@RequestMapping("/likes")
@RequiredArgsConstructor
public class LikedRecordController {

    private final ILikedRecordService likedRecordService;

    @ApiOperation("点赞或取消点赞")
    @GetMapping
    public void addLikedRecord(@RequestBody @Validated LikeRecordFormDTO dto) {
        likedRecordService.addLikedRecord(dto);
    }

    /**
     * 传一些业务id过来，查看当前用户对哪些业务点赞了
     * @param bizIds
     * @return
     */
    @ApiOperation("批量查询点赞状态")
    @GetMapping("list")
    public Set<Long> getLikesStatusByBizIds(@RequestParam("bizIds") @Validated List<Long> bizIds) {
        return likedRecordService.getLikesStatusByBizIds(bizIds);
    }
}
