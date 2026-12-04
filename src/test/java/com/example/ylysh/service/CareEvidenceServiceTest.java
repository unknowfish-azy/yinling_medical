package com.example.ylysh.service;

import com.example.ylysh.entity.CareMessage;
import com.example.ylysh.entity.CommunityVisitEvidence;
import com.example.ylysh.mapper.CareMessageMapper;
import com.example.ylysh.mapper.CommunityVisitEvidenceMapper;
import com.example.ylysh.service.impl.CareMessageServiceImpl;
import com.example.ylysh.service.impl.VisitEvidenceServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 现场存证与会话的边界规则。
 * <p>
 * 这两块最容易出错的地方不是主流程，而是「不该存的东西被存下来了」：
 * 非图片被当照片存、定位失败写成 0,0、空消息落库、家属能冒充系统消息。
 */
class CareEvidenceServiceTest {

    @TempDir
    Path tempDir;

    private CommunityVisitEvidenceMapper evidenceMapper;
    private VisitEvidenceServiceImpl evidenceService;

    private CareMessageMapper messageMapper;
    private CareMessageServiceImpl messageService;

    @BeforeEach
    void setUp() {
        evidenceMapper = mock(CommunityVisitEvidenceMapper.class);
        when(evidenceMapper.insert(any(CommunityVisitEvidence.class))).thenReturn(1);
        evidenceService = new VisitEvidenceServiceImpl();
        ReflectionTestUtils.setField(evidenceService, "baseMapper", evidenceMapper);
        ReflectionTestUtils.setField(evidenceService, "uploadDir", tempDir.toString());

        messageMapper = mock(CareMessageMapper.class);
        when(messageMapper.insert(any(CareMessage.class))).thenReturn(1);
        messageService = new CareMessageServiceImpl();
        ReflectionTestUtils.setField(messageService, "baseMapper", messageMapper);
    }

    @Test
    @DisplayName("现场照片正常落盘，文件名不带原始名，说明超长按 500 字截断")
    void storesPhotoWithoutOriginalName() {
        MockMultipartFile photo = new MockMultipartFile("photo", "王秀兰-身份证.jpg",
                "image/jpeg", new byte[]{1, 2, 3, 4});
        String longNote = "已".repeat(600);

        CommunityVisitEvidence saved = evidenceService.save(88L, 1L, "幸福社区", 11L, "李网格",
                photo, longNote, 31.2304d, 121.4737d, "幸福社区 3 号楼");

        assertTrue(saved.isHasPhoto());
        assertEquals("photo", saved.getKind());
        // 路径分隔符随平台不同，只校验目录与文件名规则，不写死 "/"
        assertTrue(saved.getFilePath().contains("visit"), "照片放在 visit 目录下");
        assertTrue(Path.of(saved.getFilePath()).getFileName().toString().startsWith("visit-"),
                "落盘文件名用随机名");
        assertFalse(saved.getFilePath().contains("王秀兰"), "落盘文件名不能带老人姓名");
        assertTrue(Files.exists(Path.of(saved.getFilePath())));

        assertEquals(500, saved.getNote().length());
        assertEquals(31.230400, saved.getLatitude().doubleValue(), 0.000001);
        assertEquals(121.473700, saved.getLongitude().doubleValue(), 0.000001);
    }

    @Test
    @DisplayName("非图片后缀拒绝入库，避免把任意文件当照片存下来")
    void rejectsNonImageFile() {
        MockMultipartFile file = new MockMultipartFile("photo", "paper.pdf",
                "application/pdf", new byte[]{1, 2});

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> evidenceService.save(88L, 1L, "幸福社区", 11L, "李网格",
                        file, null, null, null, null));

        assertTrue(error.getMessage().contains("jpg"));
        verify(evidenceMapper, never()).insert(any(CommunityVisitEvidence.class));
    }

    @Test
    @DisplayName("既没照片也没说明的存证没有意义，直接拒绝")
    void rejectsEmptyEvidence() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> evidenceService.save(88L, 1L, "幸福社区", 11L, "李网格",
                        null, "   ", null, null, null));

        assertTrue(error.getMessage().contains("请拍照或填写处置说明"));
        verify(evidenceMapper, never()).insert(any(CommunityVisitEvidence.class));
    }

    @Test
    @DisplayName("定位失败上报的 0,0 不写库，避免地图上出现指到海里的点")
    void dropsInvalidLocation() {
        CommunityVisitEvidence saved = evidenceService.save(88L, 1L, "幸福社区", 11L, "李网格",
                null, "电话联系家属，已确认服药", 0d, 0d, null);

        assertEquals("note", saved.getKind());
        assertNull(saved.getLatitude());
        assertNull(saved.getLongitude());
        assertFalse(saved.isHasPhoto());
    }

    @Test
    @DisplayName("家属不能自称系统消息，避免绕过身份校验写入不可追溯的通知")
    void rejectsForgedSystemMessage() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> messageService.append(1L, null, "幸福社区", "system", 9L, "家属",
                        "系统通知：已停药"));

        assertTrue(error.getMessage().contains("系统消息"));
        verify(messageMapper, never()).insert(any(CareMessage.class));
    }

    @Test
    @DisplayName("空白消息不落库")
    void rejectsBlankMessage() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> messageService.append(1L, null, "幸福社区", "community", 11L, "李网格", "  \n "));

        assertTrue(error.getMessage().contains("请输入消息内容"));
        verify(messageMapper, never()).insert(any(CareMessage.class));
    }

    @Test
    @DisplayName("自己发的消息不算自己未读：社区发的话家属未读、社区已读")
    void senderSideIsMarkedRead() {
        CareMessage message = messageService.append(1L, null, "幸福社区", "community",
                11L, "李网格", "明天上午上门");

        assertEquals(0, message.getReadFamily());
        assertEquals(1, message.getReadCommunity());
        assertEquals("community", message.getSenderRole());
        assertTrue(message.isFromCommunity());
        assertNotNull(message.getCreatedAt());
    }
}
