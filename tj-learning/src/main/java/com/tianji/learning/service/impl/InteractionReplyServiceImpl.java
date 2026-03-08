package com.tianji.learning.service.impl;

import com.baomidou.mybatisplus.core.metadata.OrderItem;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.tianji.api.client.user.UserClient;
import com.tianji.api.dto.user.UserDTO;
import com.tianji.common.constants.Constant;
import com.tianji.common.domain.dto.PageDTO;
import com.tianji.common.exceptions.BadRequestException;
import com.tianji.common.utils.BeanUtils;
import com.tianji.common.utils.CollUtils;
import com.tianji.common.utils.UserContext;
import com.tianji.learning.domain.dto.ReplyDTO;
import com.tianji.learning.domain.po.InteractionQuestion;
import com.tianji.learning.domain.po.InteractionReply;
import com.tianji.learning.domain.query.ReplyPageQuery;
import com.tianji.learning.domain.vo.ReplyVO;
import com.tianji.learning.enums.QuestionStatus;
import com.tianji.learning.mapper.InteractionQuestionMapper;
import com.tianji.learning.mapper.InteractionReplyMapper;
import com.tianji.learning.service.IInteractionReplyService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * <p>
 * 互动问题的回答或评论 服务实现类
 * </p>
 *
 * @author kdm
 * @since 2025-09-22
 */
@Service
@RequiredArgsConstructor
public class InteractionReplyServiceImpl extends ServiceImpl<InteractionReplyMapper, InteractionReply> implements IInteractionReplyService {

    private final InteractionQuestionMapper questionMapper;
    private final UserClient userClient;

    @Override
    public void saveReply(ReplyDTO dto) {
        // 获取当前用户id
        Long userId = UserContext.getUser();
        // 保存回答或者评论
        InteractionReply reply = BeanUtils.copyBean(dto, InteractionReply.class);
        reply.setUserId(userId);
        save(reply);
        InteractionQuestion question = questionMapper.selectById(dto.getQuestionId());
        if(dto.getAnswerId() != null){
            // 如果不是回答 累加回答下的评论次数
            InteractionReply answerInfo = getById(dto.getAnswerId()); // 回答
            answerInfo.setReplyTimes(answerInfo.getReplyTimes() + 1);  // 评论次数累加
            updateById(answerInfo);
        }else{
            // 如果是回答 修改问题表最近一次回答id 同时累加问题表回答次数
            question.setLatestAnswerId(reply.getId());
            question.setAnswerTimes(question.getAnswerTimes()+1);
        }
        if(dto.getIsStudent()){
            // 判断是否是学生提交 如果是则将问题表中该问题的status字段改为未查看
            question.setStatus(QuestionStatus.UN_CHECK);
        }
        questionMapper.updateById(question);

//        Long userId = UserContext.getUser();
//        InteractionReply reply = BeanUtils.toBean(replyDTO, InteractionReply.class);
//        reply.setUserId(userId);
//        save(reply);
//        // 3.累加评论数或者累加回答数
//        // 3.1.判断当前回复的类型是否是回答
//        boolean isAnswer = replyDTO.getAnswerId() == null;
//        if (!isAnswer) {
//            // 3.2.是评论，则需要更新上级回答的评论数量
//            lambdaUpdate()
//                    .setSql("reply_times = reply_times + 1")
//                    .eq(InteractionReply::getId, replyDTO.getAnswerId())
//                    .update();
//        }
//       // 3.3.尝试更新问题表中的状态、最近一次回答、回答数量
//        questionService.lambdaUpdate()
//                .set(isAnswer, InteractionQuestion::getLatestAnswerId, reply.getAnswerId())
//                .setSql(isAnswer, "answer_times = answer_times + 1")
//                .set(replyDTO.getIsStudent(), InteractionQuestion::getStatus, QuestionStatus.UN_CHECK.getValue())
//                .eq(InteractionQuestion::getId, replyDTO.getQuestionId())
//                .update();
    }

    @Override
    public PageDTO<ReplyVO> queryReplyVoPage(ReplyPageQuery query) {
        //1.校验questionId和answerId是否都为空
        if(query.getQuestionId()==null && query.getAnswerId()==null){
            throw new BadRequestException("问题id和回答id不能都为空");
        }
        //2.分页查询interaction_reply表
        Page<InteractionReply> page = this.lambdaQuery()
                //如果传问题id则拼接问题id条件
                .eq(query.getQuestionId() != null, InteractionReply::getQuestionId, query.getQuestionId())
                .eq(query.getAnswerId() != null, InteractionReply::getAnswerId, query.getAnswerId())
                //如果回答id没传，则查询answer_id为0的数据，也就是回答
                .eq(InteractionReply::getAnswerId, query.getAnswerId()==null ? 0L : query.getAnswerId())
                .eq(InteractionReply::getHidden, false)
                .page(query.toMpPage( // 先根据点赞数排序，点赞数相同，再按照创建时间排序
                        new OrderItem(Constant.DATA_FIELD_NAME_LIKED_TIME, false),
                        new OrderItem(Constant.DATA_FIELD_NAME_CREATE_TIME, true)));
        List<InteractionReply> records = page.getRecords();
        if(CollUtils.isEmpty(records)){
            return PageDTO.empty(0L, 0L);
        }
        //3.补全其他数据
        Set<Long> uids = new HashSet<>();
        Set<Long> targetReplyIds = new HashSet<>();
        for (InteractionReply record : records) {
            if(!record.getAnonymity()){
                uids.add(record.getUserId());
                uids.add(record.getTargetUserId());
            }
            if(record.getTargetReplyId()!=null && record.getTargetReplyId()>0){
                targetReplyIds.add(record.getTargetReplyId());
            }
        }

        //查询目标回复，如果目标回复不是匿名，则需要查询出目标回复的用户信息
        if (targetReplyIds.size() > 0) {
            List<InteractionReply> targetReplies = listByIds(targetReplyIds);
            Set<Long> targetUserIds = targetReplies.stream()
                    .filter(Predicate.not(InteractionReply::getAnonymity))
                    .map(InteractionReply::getUserId)
                    .collect(Collectors.toSet());
            uids.addAll(targetUserIds);
        }

        List<UserDTO> userDTOList = userClient.queryUserByIds(uids);
        Map<Long, UserDTO> userDTOMap = new HashMap<>();
        if (userDTOList != null) {
            userDTOMap = userDTOList.stream().collect(Collectors.toMap(UserDTO::getId, c -> c));
        }
        //4.封装vo返回
        List<ReplyVO> voList = new ArrayList<>();
        for (InteractionReply record : records) {
            ReplyVO vo = BeanUtils.copyBean(record, ReplyVO.class);
            if (!record.getAnonymity()) {
                UserDTO userDTO = userDTOMap.get(record.getUserId());
                if (userDTO != null) {
                    vo.setUserName(userDTO.getName());
                    vo.setUserIcon(userDTO.getIcon());
                    vo.setUserType(userDTO.getType());
                }
            }
            UserDTO targetUserDTO = userDTOMap.get(record.getTargetUserId());
            if (targetUserDTO != null) {
                vo.setTargetUserName(targetUserDTO.getName());
            }
            voList.add(vo);
        }
        return PageDTO.of(page, voList);
    }
}
