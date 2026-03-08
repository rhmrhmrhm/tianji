package com.tianji.learning.service.impl;

import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.tianji.api.cache.CategoryCache;
import com.tianji.api.client.course.CatalogueClient;
import com.tianji.api.client.course.CourseClient;
import com.tianji.api.client.search.SearchClient;
import com.tianji.api.client.user.UserClient;
import com.tianji.api.dto.course.CataSimpleInfoDTO;
import com.tianji.api.dto.course.CourseSimpleInfoDTO;
import com.tianji.api.dto.user.UserDTO;
import com.tianji.common.domain.dto.PageDTO;
import com.tianji.common.exceptions.BadRequestException;
import com.tianji.common.exceptions.BizIllegalException;
import com.tianji.common.utils.BeanUtils;
import com.tianji.common.utils.CollUtils;
import com.tianji.common.utils.StringUtils;
import com.tianji.common.utils.UserContext;
import com.tianji.learning.domain.dto.QuestionFormDTO;
import com.tianji.learning.domain.po.InteractionQuestion;
import com.tianji.learning.domain.po.InteractionReply;
import com.tianji.learning.domain.query.QuestionAdminPageQuery;
import com.tianji.learning.domain.query.QuestionPageQuery;
import com.tianji.learning.domain.vo.QuestionAdminVO;
import com.tianji.learning.domain.vo.QuestionVO;
import com.tianji.learning.mapper.InteractionQuestionMapper;
import com.tianji.learning.service.IInteractionQuestionService;
import com.tianji.learning.service.IInteractionReplyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * <p>
 * 互动提问的问题表 服务实现类
 * </p>
 *
 * @author kdm
 * @since 2025-09-22
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InteractionQuestionServiceImpl extends ServiceImpl<InteractionQuestionMapper, InteractionQuestion> implements IInteractionQuestionService {

    private final IInteractionReplyService replyService;
    private final UserClient userClient;
    private final SearchClient searchClient;
    private final CourseClient courseClient;
    private final CatalogueClient catalogueClient;
    private final CategoryCache categoryCache;

    @Override
    public void saveQuestion(QuestionFormDTO dto) {
        // 1.获取用户id
        Long userId = UserContext.getUser();
        // 2.dto转po
        InteractionQuestion question = BeanUtils.copyBean(dto, InteractionQuestion.class);
        question.setUserId(userId);
        // 3.保存
        save(question);
    }

    @Override
    public void updateQuestion(Long id, QuestionFormDTO dto) {
        // 1.校验
        if(StringUtils.isBlank(dto.getTitle()) || StringUtils.isBlank(dto.getDescription()) || dto.getAnonymity() == null){
            throw new BadRequestException("非法参数");
        }
        InteractionQuestion question = getById(id);
        if(question == null){
            throw new BadRequestException("非法参数");
        }
        // 修改只能修改自己的互动问题
        Long userId = UserContext.getUser();
        if(!userId.equals(question.getUserId())){
            throw new BadRequestException("不能修改别人的互动问题");
        }
        // 2.dto转po
        question.setTitle(dto.getTitle());
        question.setDescription(dto.getDescription());
        question.setAnonymity(dto.getAnonymity());
        // 修改
        updateById(question);
    }

    @Override
    public PageDTO<QuestionVO> queryQuestionPage(QuestionPageQuery query) {
        // 校验
        if(query.getCourseId() == null){
            throw new BadRequestException("课程id不能为空");
        }
        // 获取用户id
        Long userId = UserContext.getUser();
        // 分页查询互动问题表
        Page<InteractionQuestion> page = lambdaQuery()
                .select(InteractionQuestion.class,new Predicate<TableFieldInfo>(){
                    public boolean test(TableFieldInfo tableFieldInfo){
                        return !tableFieldInfo.getProperty().equals("description");  // 排除 description字段的查询
                    }
                })
                .eq(InteractionQuestion::getCourseId, query.getCourseId())
                .eq(query.getOnlyMine(), InteractionQuestion::getUserId, userId)
                .eq(query.getSectionId() != null, InteractionQuestion::getSectionId, query.getSectionId())
                .eq(InteractionQuestion::getHidden, false)
                .page(query.toMpPageDefaultSortByCreateTimeDesc());
        List<InteractionQuestion> records = page.getRecords();
        if(CollUtils.isEmpty(records)){
            return PageDTO.empty(page);
        }
        // 根据最新回答id 批量查询回答信息
        Set<Long> latestAnswerIds = new HashSet<>();
        Set<Long> userIds = new HashSet<>(); // 互动问题的用户id集合，提出问题用户id集合
        for(InteractionQuestion record : records){
            if(!record.getAnonymity()){
                userIds.add(record.getUserId());  // 提问者匿名
            }
            if(record.getLatestAnswerId() != null){
                latestAnswerIds.add(record.getLatestAnswerId());
            }
        }

        Map<Long,InteractionReply> replyMap = new HashMap<>();
        if(CollUtils.isNotEmpty(latestAnswerIds)){
            List<InteractionReply> replyList = replyService.list(Wrappers.<InteractionReply>lambdaQuery()
                    .in(InteractionReply::getId, latestAnswerIds)
                    .eq(InteractionReply::getHidden, false));  // 隐藏的回答不要查出来
            for(InteractionReply reply : replyList){
                if(!reply.getAnonymity()){  // 如果用户是匿名提问，则不显示用户名和头像
                    userIds.add(reply.getUserId()); // 将最新回答的用户id 存入userIds
                }
                replyMap.put(reply.getId(), reply);
            }
        }
        // 远程调用用户微服务 用于查询昵称和头像
        List<UserDTO> userDTOS = userClient.queryUserByIds(userIds);
        Map<Long, UserDTO> userDTOMap = userDTOS.stream().collect(Collectors.toMap(UserDTO::getId, c -> c));

        // 封装vo
        List<QuestionVO> voList = new ArrayList<>();
        for (InteractionQuestion record : records) {
            QuestionVO vo = BeanUtils.copyBean(record, QuestionVO.class);
            if(!vo.getAnonymity()){
                UserDTO userDTO = userDTOMap.get(record.getUserId());
                if(userDTO != null){
                    vo.setUserName(userDTO.getName());
                    vo.setUserIcon(userDTO.getIcon());
                }
            }
            InteractionReply reply = replyMap.get(record.getLatestAnswerId());
            if(reply != null){
                if(!reply.getAnonymity()){
                    UserDTO userDTO = userDTOMap.get(reply.getUserId());
                    if(userDTO != null){
                        vo.setLatestReplyUser(userDTO.getName()); // 最新回答的昵称
                    }
                }
                vo.setLatestReplyContent(reply.getContent()); // 最新回答的信息
            }
            voList.add(vo);
        }
        return PageDTO.of(page, voList);
    }

    @Override
    public QuestionVO queryQuestionById(Long id) {
        // 校验
        if(id == null){
            throw new BadRequestException("非法参数");
        }
        // 查询互动问题表
        InteractionQuestion question = getById(id);
        if(question == null){
            throw new BadRequestException("问题不存在");
        }
        // 如果被隐藏了就返回空
        if(question.getHidden()){
            return null;
        }

        // 封装vo返回
        QuestionVO vo = BeanUtils.copyBean(question, QuestionVO.class);

        // 如果是匿名提问不返回头像和昵称.
        if(!question.getAnonymity()){
            UserDTO userDTO = userClient.queryUserById(question.getUserId());
            if(userDTO != null){
                vo.setUserName(userDTO.getName());
                vo.setUserIcon(userDTO.getIcon());
            }
        }
        return vo;
    }

    @Override
    public PageDTO<QuestionAdminVO> queryQuestionAdminVOPage(QuestionAdminPageQuery query) {
        // 如果传了课程名称 则从es中获取对应的课程id
        String courseName = query.getCourseName();
        List<Long> cids = null;
        if(StringUtils.isNotBlank(courseName)){
            cids = searchClient.queryCoursesIdByName(courseName);
            if(CollUtils.isEmpty(cids)){
                return PageDTO.empty(0L,0L);
            }
        }
        // 查询互动问题表
        Page<InteractionQuestion> page = lambdaQuery()
                .in(CollUtils.isNotEmpty(cids),InteractionQuestion::getCourseId, cids)
                .eq(query.getStatus() != null, InteractionQuestion::getStatus, query.getStatus())
                .between(query.getBeginTime() != null && query.getEndTime() != null
                        , InteractionQuestion::getCreateTime, query.getBeginTime(), query.getEndTime())
                .page(query.toMpPageDefaultSortByCreateTimeDesc());
        List<InteractionQuestion> records = page.getRecords();
        if(CollUtils.isEmpty(records)){
            return PageDTO.empty(0L,0L);
        }

        Set<Long> uids = new HashSet<>();
        Set<Long> courseids = new HashSet<>();
        Set<Long> chapterAndSectionIds = new HashSet<>();
        for (InteractionQuestion record : records) {
            uids.add(record.getUserId());
            courseids.add(record.getCourseId());
            chapterAndSectionIds.add(record.getSectionId());
            chapterAndSectionIds.add(record.getChapterId());
        }
        // 查询用户服务 查询用户信息
        List<UserDTO> userDTOS = userClient.queryUserByIds(uids);
        if(CollUtils.isEmpty(userDTOS)){
            throw new BizIllegalException("用户不存在");
        }
        Map<Long, UserDTO> userDTOMap = userDTOS.stream().collect(Collectors.toMap(UserDTO::getId, c -> c));
        // 查询课程服务 获取课程信息
        List<CourseSimpleInfoDTO> cinfos = courseClient.getSimpleInfoList(courseids);
        if(CollUtils.isEmpty(cinfos)){
            throw new BizIllegalException("课程不存在");
        }
        Map<Long, CourseSimpleInfoDTO> cinfoMap = cinfos.stream().collect(Collectors.toMap(CourseSimpleInfoDTO::getId, c -> c));
        // 查询课程服务 获取章节信息
        List<CataSimpleInfoDTO> cataSimpleInfoDTOS = catalogueClient.batchQueryCatalogue(chapterAndSectionIds);
        if(CollUtils.isEmpty(cataSimpleInfoDTOS)){
            throw new BizIllegalException("章节信息不存在");
        }
        Map<Long, String> cataInfoDTO = cataSimpleInfoDTOS.stream().collect(Collectors.toMap(CataSimpleInfoDTO::getId, c -> c.getName()));
        // 封装vo
        List<QuestionAdminVO> voList = new ArrayList<>();
        for (InteractionQuestion record : records) {
            QuestionAdminVO adminVO = BeanUtils.copyBean(record, QuestionAdminVO.class);
            UserDTO userDTO = userDTOMap.get(record.getUserId());
            if(userDTO != null){
                adminVO.setUserName(userDTO.getName());
            }
            CourseSimpleInfoDTO cinfoDTO = cinfoMap.get(record.getCourseId());
            if(cinfoDTO != null){
                adminVO.setCourseName(cinfoDTO.getName());
                List<Long> categoryIds = cinfoDTO.getCategoryIds();
                String categoryNames = categoryCache.getCategoryNames(categoryIds);
                adminVO.setCategoryName(categoryNames);
            }
            adminVO.setChapterName(cataInfoDTO.get(record.getCourseId()));//章名称
            adminVO.setSectionName(cataInfoDTO.get(record.getSectionId()));//节名称
            // 获取课程1，2，3级分类信息

            voList.add(adminVO);
        }
        return PageDTO.of(page, voList);
    }
}
