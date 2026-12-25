package com.ticketflow.program.service;

import com.ticketflow.program.service.program.ProgramAdminService;
import com.ticketflow.program.service.program.ProgramService;

import com.ticketflow.program.entity.Program;
import com.ticketflow.program.mapper.ProgramMapper;
import com.ticketflow.program.mapper.SeatMapper;
import com.ticketflow.program.mapper.TicketCategoryMapper;
import com.ticketflow.redisson.handler.BloomFilterHandler;
import com.ticketflow.program.search.ProgramSearchIndexService;
import com.ticketflow.idgenerator.UidGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 管理端写入口的派生数据同步测试。
 * <p>
 * 盯的是「新建节目之后，详情页和搜索能不能看到它」：
 * <ul>
 *   <li>布隆过滤器只在启动时 count()==0 才全量加载，新 id 不主动 add 就永远被判成
 *       PROGRAM_NOT_EXIST（详情页 404，且重启也修不回来）；</li>
 *   <li>ES 索引同样只在启动时灌一次，新节目不 upsert 就搜不到。</li>
 * </ul>
 * 这两件事都在事务外（afterCommit）执行，所以单测里没有活跃事务时应当立即执行。
 */
@ExtendWith(MockitoExtension.class)
class ProgramAdminServiceTest {

    private static final long PROGRAM_ID = 7001L;

    @Mock
    private ProgramMapper programMapper;

    @Mock
    private TicketCategoryMapper ticketCategoryMapper;

    @Mock
    private SeatMapper seatMapper;

    @Mock
    private ProgramService programService;

    @Mock
    private ProgramSearchIndexService programSearchIndexService;

    @Mock
    private BloomFilterHandler bloomFilterHandler;

    @Mock
    private UidGenerator uidGenerator;

    @InjectMocks
    private ProgramAdminService programAdminService;

    @Test
    void 新建节目要同时写入布隆过滤器与ES索引() {
        when(uidGenerator.getUid()).thenReturn(PROGRAM_ID);
        Program program = new Program();

        programAdminService.saveProgram(program);

        verify(bloomFilterHandler).add(String.valueOf(PROGRAM_ID));
        verify(programSearchIndexService).indexProgram(PROGRAM_ID);
    }

    @Test
    void 更新节目要刷新ES索引() {
        Program program = new Program();
        program.setId(PROGRAM_ID);
        when(programMapper.selectById(PROGRAM_ID)).thenReturn(program);

        programAdminService.updateProgram(program);

        verify(programSearchIndexService).indexProgram(PROGRAM_ID);
    }

    @Test
    void 布隆过滤器写入失败不能影响管理端保存() {
        when(uidGenerator.getUid()).thenReturn(PROGRAM_ID);
        when(bloomFilterHandler.add(any())).thenThrow(new IllegalStateException("redis down"));
        Program program = new Program();

        // 不抛异常：DB 已经提交，缓存穿透防护写失败不该让运营看到「保存失败」
        programAdminService.saveProgram(program);

        verify(programSearchIndexService).indexProgram(PROGRAM_ID);
    }
}
