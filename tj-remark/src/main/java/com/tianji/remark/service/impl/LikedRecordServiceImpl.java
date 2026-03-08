//package com.tianji.remark.service.impl;
//
//import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
//import com.tianji.common.autoconfigure.mq.RabbitMqHelper;
//import com.tianji.common.constants.MqConstants;
//import com.tianji.common.utils.CollUtils;
//import com.tianji.common.utils.StringUtils;
//import com.tianji.common.utils.UserContext;
//import com.tianji.remark.domain.dto.LikeRecordFormDTO;
//import com.tianji.remark.domain.dto.LikedTimesDTO;
//import com.tianji.remark.domain.po.LikedRecord;
//import com.tianji.remark.mapper.LikedRecordMapper;
//import com.tianji.remark.service.ILikedRecordService;
//import lombok.RequiredArgsConstructor;
//import lombok.extern.slf4j.Slf4j;
//import org.springframework.stereotype.Service;
//
//import java.util.List;
//import java.util.Set;
//import java.util.stream.Collectors;
//
///**
// * <p>
// * 点赞记录表 服务实现类
// * </p>
// *
// * @author kdm
// * @since 2025-09-24
// */
//@Slf4j
//@Service
//@RequiredArgsConstructor
//public class LikedRecordServiceImpl extends ServiceImpl<LikedRecordMapper, LikedRecord> implements ILikedRecordService {
//
//    private final RabbitMqHelper rabbitMqHelper;
//
//    @Override
//    public void addLikedRecord(LikeRecordFormDTO dto) {
//        // 获取当前登录用户id
//        Long userId = UserContext.getUser();
//        boolean flag = true;
//        if(dto.getLiked()){
//            // 点赞逻辑
//            flag = liked(dto,userId);
//        }else {
//            // 取消赞逻辑
//            flag = unliked(dto,userId);
//        }
//        if(!flag){
//            return;
//        }
//        // 统计该业务下的总点赞数
//        Integer totalLikesNum = lambdaQuery()
//                .eq(LikedRecord::getBizId, dto.getBizId())
//                .count();
//        // 发送消息到mq 更具业务类型发送到对应的业务去保存点赞数量
//        String routingKey = StringUtils.format(MqConstants.Key.LIKED_TIMES_KEY_TEMPLATE, dto.getBizType());
//        LikedTimesDTO msg = new LikedTimesDTO();
//        msg.setBizId(dto.getBizId());
//        msg.setLikedTimes(totalLikesNum);
//        log.debug("发送点赞消息 {}",msg);
//        rabbitMqHelper.send(
//                MqConstants.Exchange.LIKE_RECORD_EXCHANGE,
//                routingKey,
//                msg);
//    }
//
//    @Override
//    public Set<Long> getLikesStatusByBizIds(List<Long> bizIds) {
//        if(CollUtils.isEmpty(bizIds)){
//            return CollUtils.emptySet();
//        }
//        // 获取用户id
//        Long userId = UserContext.getUser();
//        // 查点赞记录表
//        List<LikedRecord> recordList = lambdaQuery()
//                .in(LikedRecord::getBizId, bizIds)
//                .eq(LikedRecord::getUserId, userId)
//                .list();
//        // 将查询道德bizid转集合返回
//        Set<Long> likedBizIds = recordList.stream().map(LikedRecord::getBizId).collect(Collectors.toSet());
//        return likedBizIds;
//    }
//
//    private boolean unliked(LikeRecordFormDTO dto,Long userId) {
//        LikedRecord record = lambdaQuery()
//                .eq(LikedRecord::getUserId, userId)
//                .eq(LikedRecord::getBizId, dto.getBizId())
//                .one();
//        if(record == null){
//            return false;
//        }
//        // 删除点赞记录
//        boolean result = removeById(record.getId());
//        return result;
//    }
//
//    private boolean liked(LikeRecordFormDTO dto,Long userId) {
//        LikedRecord record = lambdaQuery()
//                .eq(LikedRecord::getUserId, userId)
//                .eq(LikedRecord::getBizId, dto.getBizId())
//                .one();
//        if(record != null){
//            return false;
//        }
//        // 保存点赞数据在表中
//        LikedRecord likedRecord = new LikedRecord();
//        likedRecord.setUserId(userId);
//        likedRecord.setBizId(dto.getBizId());
//        likedRecord.setBizType(dto.getBizType());
//        boolean result = save(likedRecord);
//        return result;
//    }
//}
