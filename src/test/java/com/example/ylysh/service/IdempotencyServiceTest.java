package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.example.ylysh.entity.OperationIdempotency;
import com.example.ylysh.mapper.OperationIdempotencyMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 幂等键占位、完成与释放。
 */
@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    @Mock
    private OperationIdempotencyMapper mapper;

    @InjectMocks
    private IdempotencyService service;

    @Test
    @DisplayName("首次请求占位成功并返回记录ID")
    void claimReturnsIdForFirstRequest() {
        doAnswer(invocation -> {
            OperationIdempotency record = invocation.getArgument(0);
            record.setId(7L);
            return 1;
        }).when(mapper).insert(any(OperationIdempotency.class));

        Long id = service.claim("ELDER", 1L, "VOICE_CONFIRM", 10L, "key-1");

        assertEquals(7L, id);
        verify(mapper).insert(any(OperationIdempotency.class));
    }

    @Test
    @DisplayName("唯一键冲突视为重复请求，不再获得执行权")
    void claimReturnsNullForDuplicate() {
        doThrow(new DuplicateKeyException("duplicate"))
                .when(mapper).insert(any(OperationIdempotency.class));

        assertNull(service.claim("ELDER", 1L, "VOICE_CONFIRM", 10L, "key-1"));
    }

    @Test
    @DisplayName("空幂等键不启用幂等控制")
    void blankKeyIsIgnored() {
        assertNull(service.claim("ELDER", 1L, "VOICE_CONFIRM", 10L, "  "));
        assertFalse(service.find("ELDER", 1L, "VOICE_CONFIRM", 10L, null).isPresent());
        verify(mapper, never()).insert(any(OperationIdempotency.class));
    }

    @Test
    @DisplayName("完成后写入成功结果快照")
    void completeStoresResult() {
        service.complete(7L, "{\"status\":3}");

        verify(mapper).update(any(OperationIdempotency.class), any(Wrapper.class));
    }

    @Test
    @DisplayName("失败释放只删除占位中的记录")
    void releaseDeletesProcessingOnly() {
        service.release(7L);

        verify(mapper).delete(any(Wrapper.class));
    }

    @Test
    @DisplayName("查询已有幂等记录")
    void findReturnsRecord() {
        OperationIdempotency record = new OperationIdempotency();
        record.setId(7L);
        record.setStatus(OperationIdempotency.STATUS_SUCCESS);
        when(mapper.selectOne(any(Wrapper.class))).thenReturn(record);

        Optional<OperationIdempotency> found = service.find(
                "elder", 1L, "voice_confirm", 10L, "key-1");

        assertTrue(found.isPresent());
        assertEquals(OperationIdempotency.STATUS_SUCCESS, found.get().getStatus());
    }
}