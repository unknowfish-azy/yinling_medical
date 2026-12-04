package com.example.ylysh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.ylysh.entity.CommunityWorkOrderSeq;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface CommunityWorkOrderSeqMapper extends BaseMapper<CommunityWorkOrderSeq> {

    /** 原子自增当日序号：存在则 +1，不存在则从 1 开始 */
    @Insert("INSERT INTO community_work_order_seq(seq_day, seq, updated_at) VALUES(#{day}, 1, NOW()) "
            + "ON DUPLICATE KEY UPDATE seq = seq + 1, updated_at = NOW()")
    int increase(@Param("day") String day);

    @Select("SELECT seq FROM community_work_order_seq WHERE seq_day = #{day}")
    Integer currentSeq(@Param("day") String day);

    /**
     * 建单时加锁读：普通 SELECT 在 REPEATABLE READ 下会固定旧快照，
     * 当天第一单并发创建时两个事务可能都读到 null，进而生成重复单号。
     */
    @Select("SELECT seq FROM community_work_order_seq WHERE seq_day = #{day} FOR UPDATE")
    Integer currentSeqForUpdate(@Param("day") String day);

    /** 首次使用时按当日已有工单数初始化，避免与历史单号冲突 */
    @Insert("INSERT IGNORE INTO community_work_order_seq(seq_day, seq, updated_at) VALUES(#{day}, #{seq}, NOW())")
    int seed(@Param("day") String day, @Param("seq") int seq);
}
