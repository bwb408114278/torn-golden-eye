package pn.torn.goldeneye.configuration.socket;

import jakarta.websocket.RemoteEndpoint;
import jakarta.websocket.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;
import pn.torn.goldeneye.base.bot.BotSocketReqParam;
import pn.torn.goldeneye.configuration.socket.dispatch.BotMessageDispatcher;

import java.io.IOException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 机器人Socket客户端断连重连修复测试。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.29
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("BotSocketClient 断连重连测试")
class BotSocketClientTest {
    @Mock
    private ThreadPoolTaskExecutor virtualThreadExecutor;
    @Mock
    private BotMessageDispatcher messageDispatcher;
    @Mock
    private Session session;
    @Mock
    private ScheduledExecutorService connectionMonitor;
    @Mock
    private ScheduledExecutorService reconnectScheduler;

    private BotSocketClient client;

    @BeforeEach
    void setUp() {
        client = new BotSocketClient(virtualThreadExecutor, messageDispatcher);
        replaceOriginalExecutor("connectionMonitor", connectionMonitor);
        replaceOriginalExecutor("reconnectScheduler", reconnectScheduler);
    }

    @Test
    @DisplayName("心跳超时后关闭旧连接、置为未连接并调度重连")
    void checkConnectionHealth_heartbeatTimeout_shouldCloseOldConnectionAndReconnect() throws Exception {
        prepareConnectedSession();
        when(session.isOpen()).thenReturn(true);
        heartbeatTime().set(System.currentTimeMillis() - 60_000L);

        client.checkConnectionHealth();

        assertFalse(isConnected().get());
        verify(session).close();
        ArgumentCaptor<Runnable> runnableCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(reconnectScheduler).schedule(runnableCaptor.capture(), anyLong(), eq(TimeUnit.SECONDS));
        assertNull(sessionRef().get());
    }

    @Test
    @DisplayName("发送消息异常后关闭旧连接、置为未连接并调度重连")
    void sendMessage_sendException_shouldCloseOldConnectionAndReconnect() throws Exception {
        prepareConnectedSession();
        when(session.isOpen()).thenReturn(true);
        RemoteEndpoint.Basic basicRemote = mock(RemoteEndpoint.Basic.class);
        when(session.getBasicRemote()).thenReturn(basicRemote);
        doThrow(new IOException("send failed")).when(basicRemote).sendText(anyString());

        client.sendMessage(new TestSocketParam());

        assertFalse(isConnected().get());
        verify(session).close();
        verify(reconnectScheduler).schedule(org.mockito.ArgumentMatchers.any(Runnable.class), anyLong(),
                eq(TimeUnit.SECONDS));
        assertNull(sessionRef().get());
    }

    @Test
    @DisplayName("shutdown 同时关闭重连调度线程池")
    void shutdown_shouldShutdownReconnectScheduler() {
        client.shutdown();

        verify(connectionMonitor).shutdownNow();
        verify(reconnectScheduler).shutdownNow();
        verify(virtualThreadExecutor).shutdown();
    }

    /**
     * 准备已连接状态的会话与心跳时间。
     */
    @SuppressWarnings("unchecked")
    private void prepareConnectedSession() {
        isConnected().set(true);
        heartbeatTime().set(System.currentTimeMillis());
        sessionRef().set(session);
    }

    /**
     * 替换构造时创建的真实调度线程池并关闭原线程池。
     *
     * @param fieldName   字段名
     * @param replacement 替换后的调度线程池
     */
    private void replaceOriginalExecutor(String fieldName, ScheduledExecutorService replacement) {
        ScheduledExecutorService original = (ScheduledExecutorService) ReflectionTestUtils.getField(client, fieldName);
        if (original != null) {
            original.shutdownNow();
        }
        ReflectionTestUtils.setField(client, fieldName, replacement);
    }

    /**
     * 获取连接状态。
     *
     * @return 连接状态原子布尔
     */
    private AtomicBoolean isConnected() {
        return (AtomicBoolean) ReflectionTestUtils.getField(client, "isConnected");
    }

    /**
     * 获取最近心跳时间。
     *
     * @return 最近心跳时间原子长整型
     */
    private AtomicLong heartbeatTime() {
        return (AtomicLong) ReflectionTestUtils.getField(client, "lastHeartbeatTime");
    }

    /**
     * 获取当前会话引用。
     *
     * @return 当前会话引用
     */
    @SuppressWarnings("unchecked")
    private AtomicReference<Session> sessionRef() {
        return (AtomicReference<Session>) ReflectionTestUtils.getField(client, "sessionRef");
    }

    /**
     * 测试用Socket请求参数。
     */
    private static class TestSocketParam implements BotSocketReqParam {
        @Override
        public String getAction() {
            return "test_action";
        }
    }
}
