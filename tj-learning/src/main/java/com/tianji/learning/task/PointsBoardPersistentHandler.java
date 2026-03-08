package com.tianji.learning.task;

import com.tianji.common.utils.CollUtils;
import com.tianji.learning.constants.LearningConstants;
import com.tianji.learning.constants.RedisConstants;
import com.tianji.learning.domain.po.PointsBoard;
import com.tianji.learning.domain.po.PointsBoardSeason;
import com.tianji.learning.service.IPointsBoardSeasonService;
import com.tianji.learning.service.IPointsBoardService;
import com.tianji.learning.utils.TableInfoContext;
import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class PointsBoardPersistentHandler {

    private final IPointsBoardSeasonService pointsBoardSeasonService;
    private final IPointsBoardService pointsBoardService;
    private final StringRedisTemplate redisTemplate;

    // @Scheduled(cron = "0 0 3 1 * ?")
    @XxlJob("createTableJob")
    public void createPointsBoard() {
        log.debug("执行xxljob");
        System.out.println("sout执行xxljob");
        // 获取上个月当前时间点
        LocalDate time = LocalDate.now().minusMonths(1);
        // 查询赛季表获取赛季id
        PointsBoardSeason one = pointsBoardSeasonService
                .lambdaQuery()
                .le(PointsBoardSeason::getBeginTime, time)
                .ge(PointsBoardSeason::getEndTime, time)
                .one();
        if(one == null) {
            return ;
        }
        // 创建上赛季榜表单
        pointsBoardSeasonService.createPointsBoardLatestTable(one.getId());
    }

    @XxlJob("savePointsBoard2DB")
    public void  savePointsBoard2DB(PointsBoardSeason pointsBoardSeason) {
        // 获取上个月当前时间点
        LocalDate time = LocalDate.now().minusMonths(1);
        // 查询赛季表points_board_season
        PointsBoardSeason one = pointsBoardSeasonService
                .lambdaQuery()
                .le(PointsBoardSeason::getBeginTime, time)
                .ge(PointsBoardSeason::getEndTime, time)
                .one();
        if(one == null) {
            return ;
        }
        // 计算动态表明 并存入ThreadLocal
        String tableName = LearningConstants.POINTS_BOARD_TABLE_PREFIX + one.getId();
        log.debug("动态表明为{}", tableName);
        TableInfoContext.setInfo(tableName);
        // 分页获取redis上赛季积分排行榜数据是否存在
        String format = time.format(DateTimeFormatter.ofPattern("yyyyMM"));
        String key = RedisConstants.POINTS_BOARD_KEY_PREFIX + format;

        int shardIndex = XxlJobHelper.getShardIndex();
        int shardTotal = XxlJobHelper.getShardTotal();

        int PageNo = shardIndex + 1; // 页码
        int PageSize = 1000;
        while (true){
            log.debug("处理第 {} 页数据",PageNo);
            List<PointsBoard> pointsBoardList = pointsBoardService.queryCurrentBoard(key, PageNo, PageSize);
            if(CollUtils.isEmpty(pointsBoardList)) {
                break;
            }
            PageNo += shardTotal;

            // 持久到db相应的赛季表中  批量新增
            for (PointsBoard pointsBoard : pointsBoardList) {
                pointsBoard.setId(Long.valueOf(pointsBoard.getRank()));
                pointsBoard.setRank(null);
            }
            pointsBoardService.saveBatch(pointsBoardList);
        }

        // 清理ThreadLocal
        TableInfoContext.remove();
    }

    @XxlJob("clearPointsBoardFromRedis")
    public void clearPointsBoardFromRedis(){
        // 1.获取上月时间
        LocalDateTime time = LocalDateTime.now().minusMonths(1);
        // 2.计算key
        String format = time.format(DateTimeFormatter.ofPattern("yyyyMM"));
        String key = RedisConstants.POINTS_BOARD_KEY_PREFIX + format;
        // 3.删除
        redisTemplate.unlink(key);
    }

}
