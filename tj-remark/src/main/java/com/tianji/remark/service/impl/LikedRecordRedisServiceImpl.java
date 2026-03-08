package com.tianji.remark.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.tianji.common.autoconfigure.mq.RabbitMqHelper;
import com.tianji.common.constants.MqConstants;
import com.tianji.common.utils.CollUtils;
import com.tianji.common.utils.StringUtils;
import com.tianji.common.utils.UserContext;
import com.tianji.remark.constants.RedisConstants;
import com.tianji.remark.domain.dto.LikeRecordFormDTO;
import com.tianji.remark.domain.dto.LikedTimesDTO;
import com.tianji.remark.domain.po.LikedRecord;
import com.tianji.remark.mapper.LikedRecordMapper;
import com.tianji.remark.service.ILikedRecordService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.StringRedisConnection;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * <p>
 * 点赞记录表 服务实现类
 * </p>
 *
 * @author kdm
 * @since 2025-09-24
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LikedRecordRedisServiceImpl extends ServiceImpl<LikedRecordMapper, LikedRecord> implements ILikedRecordService {

    private final RabbitMqHelper rabbitMqHelper;
    private final StringRedisTemplate redisTemplate;

    @Override
    public void addLikedRecord(LikeRecordFormDTO dto) {
        // 获取当前登录用户id
        Long userId = UserContext.getUser();
        boolean flag = true;
        if(dto.getLiked()){
            // 点赞逻辑
            flag = liked(dto,userId);
        }else {
            // 取消赞逻辑
            flag = unliked(dto,userId);
        }
        if(!flag){
            return;
        }
        String key = RedisConstants.LIKE_BIZ_KEY_PREFIX + dto.getBizId();
        Long totalLikesNum = redisTemplate.opsForSet().size(key);
        if(totalLikesNum == null){
            return;
        }
        // 采用zset结构缓存点赞的总数
        String bizTypeTotalLikeKey = RedisConstants.LIKE_COUNT_KEY_PREFIX + dto.getBizType();
        redisTemplate.opsForZSet().add(bizTypeTotalLikeKey,dto.getBizId().toString(),totalLikesNum);
    }

    @Override
    public Set<Long> getLikesStatusByBizIds(List<Long> bizIds) {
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
        // 获取用户

//        Long userId = UserContext.getUser();
//        if(CollUtils.isEmpty(bizIds)){
//            return CollUtils.emptySet();
//        }
//        // 循环bizIds
//        Set<Long> likedBizIds = new HashSet<>();
//        for(Long bizId : bizIds){
//            // 判断该业务id 的点赞用户集合中是否包含当前用户
//            Boolean member = redisTemplate.opsForSet().isMember(RedisConstants.LIKE_BIZ_KEY_PREFIX + bizId, userId.toString());
//            if(member){
//                likedBizIds.add(bizId);
//            }
//        }
//        return likedBizIds;

        /**
         * 使用redis的管道
         */
            // 1.获取登录用户id
            Long userId = UserContext.getUser();
            // 2.查询点赞状态
            List<Object> objects = redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
                StringRedisConnection src = (StringRedisConnection) connection;
                for (Long bizId : bizIds) {
                    String key = RedisConstants.LIKE_BIZ_KEY_PREFIX + bizId;
                    src.sIsMember(key, userId.toString());
                }
                return null;
            });
            // 3.返回结果
            return IntStream.range(0, objects.size()) // 创建从0到集合size的流
                    .filter(i -> (boolean) objects.get(i)) // 遍历每个元素，保留结果为true的角标i
                    .mapToObj(bizIds::get)// 用角标i取bizIds中的对应数据，就是点赞过的id
                    .collect(Collectors.toSet());// 收集
    }

    @Override
    public void readLikedTimesAndSendMessage(String bizType, int maxBizSize) {
        // 拼接key
        String bizTypeTotalLikeKey = RedisConstants.LIKE_COUNT_KEY_PREFIX + bizType;
        List<LikedTimesDTO> list = new ArrayList<>();
        // 从redis的zset结构中去maxBizSize 的 业务点赞信息
        Set<ZSetOperations.TypedTuple<String>> typedTuples = redisTemplate.opsForZSet().popMin(bizTypeTotalLikeKey, maxBizSize);  // 获取并移除
        for (ZSetOperations.TypedTuple<String> typedTuple : typedTuples) {
            String bizId = typedTuple.getValue();
            Double likedTimes = typedTuple.getScore();
            if(StringUtils.isBlank(bizId) || likedTimes == null){
                continue;
            }
            // 封装LikedTimesDTO
            LikedTimesDTO msg = new LikedTimesDTO(Long.valueOf(bizId),likedTimes.intValue());
            list.add(msg);
        }
        // 发送消息到mq 更具业务类型发送到对应的业务去保存点赞数量
        if(CollUtils.isNotEmpty(list)){
            log.debug("批量发送点赞消息 {}",list);
            String routingKey = StringUtils.format(MqConstants.Key.LIKED_TIMES_KEY_TEMPLATE, bizType);
            rabbitMqHelper.send(
                    MqConstants.Exchange.LIKE_RECORD_EXCHANGE,
                    routingKey,
                    list);
        }
    }

    private boolean unliked(LikeRecordFormDTO dto,Long userId) {
        String key = RedisConstants.LIKE_BIZ_KEY_PREFIX + dto.getBizId();
        Long result = redisTemplate.opsForSet().remove(key,userId.toString());
        return result != null && result > 0;
    }

    private boolean liked(LikeRecordFormDTO dto,Long userId) {
        // 拼接key
        String key = RedisConstants.LIKE_BIZ_KEY_PREFIX + dto.getBizId();
        Long result = redisTemplate.opsForSet().add(key, userId.toString());
        return result != null && result > 0;
    }
}
