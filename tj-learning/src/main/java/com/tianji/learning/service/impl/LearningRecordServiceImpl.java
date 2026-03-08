package com.tianji.learning.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.tianji.api.client.course.CourseClient;
import com.tianji.api.dto.course.CourseFullInfoDTO;
import com.tianji.api.dto.leanring.LearningLessonDTO;
import com.tianji.api.dto.leanring.LearningRecordDTO;
import com.tianji.common.exceptions.BizIllegalException;
import com.tianji.common.exceptions.DbException;
import com.tianji.common.utils.BeanUtils;
import com.tianji.common.utils.UserContext;
import com.tianji.learning.domain.dto.LearningRecordFormDTO;
import com.tianji.learning.domain.po.LearningLesson;
import com.tianji.learning.domain.po.LearningRecord;
import com.tianji.learning.enums.LessonStatus;
import com.tianji.learning.enums.SectionType;
import com.tianji.learning.mapper.LearningRecordMapper;
import com.tianji.learning.service.ILearningLessonService;
import com.tianji.learning.service.ILearningRecordService;
import com.tianji.learning.utils.LearningRecordDelayTaskHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * <p>
 * 学习记录表 服务实现类
 * </p>
 *
 * @author kdm
 * @since 2025-09-19
 */
@Service
@RequiredArgsConstructor
public class LearningRecordServiceImpl extends ServiceImpl<LearningRecordMapper, LearningRecord> implements ILearningRecordService {

    private final ILearningLessonService lessonService;
    private final CourseClient courseClient;
    private final LearningRecordDelayTaskHandler taskHandler;

    @Override
    public LearningLessonDTO queryLearningRecordByCourse(Long courseId) {
        // 获取当前用户id
        Long userId = UserContext.getUser();
        // 查询课表信息
        LearningLesson lesson = lessonService.lambdaQuery()
                .eq(LearningLesson::getCourseId, courseId)
                .eq(LearningLesson::getUserId, userId)
                .one();
        if(lesson == null) {
            throw new BizIllegalException("该课程未加入课表");
        }
        // 查询学习记录
        List<LearningRecord> recordList = lambdaQuery()
                .eq(LearningRecord::getLessonId, lesson.getId())
                .list();
        // 封装结果返回
        LearningLessonDTO dto = new LearningLessonDTO();
        dto.setId(lesson.getId()); // 课表id
        dto.setLatestSectionId(lesson.getLatestSectionId()); // 最近学习的小节id
        List<LearningRecordDTO> dtoList = BeanUtils.copyList(recordList, LearningRecordDTO.class);
        dto.setRecords(dtoList);
        return dto;
    }

    @Override
    public void addLearningRecord(LearningRecordFormDTO dto) {
        // 1.获取当前用户id
        Long userId = UserContext.getUser();
        // 2.处理学习记录
        boolean isFinished = false;
        if(dto.getSectionType().equals(SectionType.VIDEO)){
            // 2.1提交视频播放记录
            isFinished = handleVideoRecord(userId,dto);
        }else{
            // 2.2提交考试记录
            isFinished = handleExamRecord(userId,dto);
        }
        // 3.处理课表数据
        if(!isFinished){  // 如果本小节 不是第一次学完，不用处理课表数据
            return;
        }
        handleLessonDate(dto);
    }

    private void handleLessonDate(LearningRecordFormDTO dto) {
        // 查询课表数据
        LearningLesson lesson = lessonService.getById(dto.getLessonId());
        if(lesson == null){
            throw new BizIllegalException("课表不存在");
        }
        // 判断是否是第一次学完
        boolean allFinished = false;

        // 远程调用课程服务，得到课程信息
        CourseFullInfoDTO cinfo = courseClient.getCourseInfoById(lesson.getCourseId(), false, false);
        if(cinfo == null){
            throw new BizIllegalException("课程不存在");
        }
        // 如果是第一次学完，判断该用户对课程下的全部小节是否学完
        Integer sectionNum = cinfo.getSectionNum(); // 课程的小节总数
        Integer learnedSections = lesson.getLearnedSections(); // 以学小节总数
        allFinished = learnedSections + 1 >= sectionNum;

        // 更新课表数据
        boolean result = lessonService.lambdaUpdate()
                .set(lesson.getStatus() == LessonStatus.NOT_BEGIN,LearningLesson::getStatus,LessonStatus.LEARNING)
                .set(allFinished, LearningLesson::getStatus, LessonStatus.FINISHED)
                .set(LearningLesson::getLatestSectionId, dto.getSectionId())
                .set(LearningLesson::getLatestLearnTime, dto.getCommitTime())
                .setSql("learned_sections = learned_sections + 1")
                .eq(LearningLesson::getId, lesson.getId())
                .update();

    }

    private boolean handleVideoRecord(Long userId, LearningRecordFormDTO dto) {
        // 查询学习记录
        LearningRecord learningRecord = queryOldRecord(dto.getLessonId(),dto.getSectionId());
//        LearningRecord learningRecord = lambdaQuery()
//                .eq(LearningRecord::getSectionId,dto.getSectionId())
//                .eq(LearningRecord::getLessonId, dto.getLessonId())
//                .one();
        if(learningRecord == null) {
            // 不存在就新增学习记录
            LearningRecord record = BeanUtils.copyBean(dto, LearningRecord.class);
            record.setUserId(userId);
            boolean result = save(record);
            if(!result){
                throw new DbException("新增学习记录失败");
            }
            return false;
        }
        // 存在更新学习记录
        boolean isFinished = !learningRecord.getFinished() && dto.getMoment()*2 >= dto.getDuration();
        if(!isFinished){
            LearningRecord record = new LearningRecord();
            record.setLessonId(dto.getLessonId());
            record.setSectionId(dto.getSectionId());
            record.setMoment(dto.getMoment());
            record.setFinished(learningRecord.getFinished());
            record.setId(learningRecord.getId());
            taskHandler.addLearningRecordTask(record);
            return false;
        }
        boolean result = lambdaUpdate()
                .set(LearningRecord::getMoment, dto.getMoment())
                .set(isFinished, LearningRecord::getFinished, true)
                .set(isFinished, LearningRecord::getFinishTime, dto.getCommitTime())
                .eq(LearningRecord::getId, learningRecord.getId())
                .update();
        if(!result){
            throw new DbException("更新视频学习记录失败");
        }
        // 清理redis缓存
        taskHandler.cleanRecordCache(dto.getLessonId(),dto.getSectionId());
        return true;
    }

    private LearningRecord queryOldRecord(Long lessonId, Long sectionId) {
        // 查询缓存
        LearningRecord cache = taskHandler.readRecordCache(lessonId, sectionId);
        // 如果命中直接返回
        if(cache != null){
            return cache;
        }
        // 如果未命中查db
        LearningRecord dbRecord = lambdaQuery()
                .eq(LearningRecord::getSectionId, sectionId)
                .eq(LearningRecord::getLessonId, lessonId)
                .one();
        if(dbRecord == null){
            return null;
        }
        // 保存到redis
        taskHandler.writeRecordCache(dbRecord);
        return dbRecord;
    }

    private boolean handleExamRecord(Long userId, LearningRecordFormDTO dto) {
        // dto转换po
        LearningRecord record = BeanUtils.copyBean(dto, LearningRecord.class);
        record.setUserId(userId);
        record.setFinished(true);
        record.setFinishTime(dto.getCommitTime());
        // 保存学习记录
        boolean result = save(record);
        if(!result){
            throw new DbException("新增考试记录失败");
        }
        return true;
    }
}
