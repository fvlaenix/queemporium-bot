package com.fvlaenix.queemporium.grpc

import com.fvlaenix.duplicate.protobuf.GetCompressionSizeResponse
import com.fvlaenix.queemporium.builder.createEnvironment
import com.fvlaenix.queemporium.configuration.DuplicateImageServiceConfig
import com.fvlaenix.queemporium.database.CompressSize
import com.fvlaenix.queemporium.features.FeatureKeys
import com.fvlaenix.queemporium.mock.createTestAttachment
import com.fvlaenix.queemporium.service.DuplicateImageService
import com.fvlaenix.queemporium.service.DuplicateImageServiceImpl
import com.fvlaenix.queemporium.testing.dsl.ChannelResolver
import com.fvlaenix.queemporium.testing.dsl.GuildResolver
import io.grpc.Status
import io.grpc.StatusException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.events.session.ReadyEvent
import org.junit.jupiter.api.AfterEach
import com.fvlaenix.queemporium.testing.log.expectLogs
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The bot keeps one long-lived gRPC channel to duplicate-images, retries `UNAVAILABLE`, puts a deadline on every
 * call and stays online when the service is down.
 */
class DuplicateServiceChannelResilienceTest : BaseGrpcTest() {
  private val createdServices = mutableListOf<DuplicateImageServiceImpl>()

  override fun duplicateServiceConfig(port: Int) = super.duplicateServiceConfig(port).copy(
    maxAttempts = 4,
    startupMaxAttempts = 3
  )

  override fun getFeaturesForTest(): Array<String> {
    return arrayOf(FeatureKeys.ONLINE_COMPARE, FeatureKeys.MESSAGES_STORE)
  }

  @AfterEach
  fun closeServices() {
    createdServices.forEach { it.close() }
  }

  private fun createService(
    config: DuplicateImageServiceConfig = duplicateServiceConfig(serverPort)
  ): DuplicateImageServiceImpl = DuplicateImageServiceImpl(config).also { createdServices.add(it) }

  private val channelUtilsLogger = "com.fvlaenix.queemporium.utils.ChannelUtils"
  private val serviceLogger = "com.fvlaenix.queemporium.service.DuplicateImageServiceImpl"
  private val onlineCompareLogger = "com.fvlaenix.queemporium.commands.duplicate.OnlinePictureCompare"

  private val deleteData = listOf(DuplicateImageService.DeleteImageData("message", 0))

  private fun readyEvent(jda: JDA = mockk(relaxed = true)): ReadyEvent {
    val event = mockk<ReadyEvent>()
    every { event.jda } returns jda
    return event
  }

  @Test
  fun `test one channel is reused for many calls`(): Unit = runBlocking {
    val service = createService()
    val event = readyEvent()

    service.checkServerAliveness(event)
    repeat(5) { service.deleteImage(deleteData) }
    service.checkServerAliveness(event)

    assertEquals(1, grpcServer.acceptedConnections.get(), "all calls must share one connection")
    // isAlive + compression size, 5 deletes, isAlive + compression size
    assertEquals(9, duplicateService.requests.size)
  }

  @Test
  fun `test concurrent calls share one channel`(): Unit = runBlocking {
    val service = createService()

    val jobs = (0 until 20).map { i ->
      async(Dispatchers.Default) {
        service.deleteImage(listOf(DuplicateImageService.DeleteImageData("message-$i", 0)))
      }
    }
    jobs.awaitAll()

    assertEquals(1, grpcServer.acceptedConnections.get())
    assertEquals(20, duplicateService.requests.size)
  }

  @Test
  fun `test close shuts down channel and rejects later calls`(): Unit = runBlocking {
    val service = createService()
    service.deleteImage(deleteData)

    service.close()
    service.close() // idempotent

    assertThrows<IllegalStateException> { service.deleteImage(deleteData) }
  }

  @Test
  fun `test close without any call is a no-op`() {
    createService().close()
    assertEquals(0, grpcServer.acceptedConnections.get(), "channel is created lazily")
  }

  @Test
  fun `test call succeeds after transient unavailability`(): Unit = runBlocking {
    expectLogs {
      warn(channelUtilsLogger, count = 2)
    }
    val service = createService()
    duplicateService.unavailableCallsRemaining.set(2)

    service.deleteImage(deleteData)

    // two failed attempts and the successful one, all over one connection
    assertEquals(3, duplicateService.requests.size)
    assertEquals(0, duplicateService.unavailableCallsRemaining.get())
    assertEquals(1, grpcServer.acceptedConnections.get())
  }

  @Test
  fun `test call fails when unavailability outlasts retries`(): Unit = runBlocking {
    expectLogs {
      warn(channelUtilsLogger, count = 2)
    }
    val service = createService(duplicateServiceConfig(serverPort).copy(maxAttempts = 3))
    simulateServerUnavailable()

    val exception = assertThrows<StatusException> { service.deleteImage(deleteData) }

    assertEquals(Status.Code.UNAVAILABLE, exception.status.code)
    assertEquals(3, duplicateService.requests.size)
  }

  @Test
  fun `test every call has a deadline and deadline exceeded is not retried`(): Unit = runBlocking {
    val service = createService(duplicateServiceConfig(serverPort).copy(requestTimeoutMs = 200))
    simulateServerTimeout(timeoutMs = 10_000)

    val startedAt = System.nanoTime()
    val exception = assertThrows<StatusException> { service.deleteImage(deleteData) }
    val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000

    assertEquals(Status.Code.DEADLINE_EXCEEDED, exception.status.code)
    assertTrue(elapsedMs < 5_000, "call must give up on its deadline, took $elapsedMs ms")
    assertEquals(1, duplicateService.requests.size, "DEADLINE_EXCEEDED must not be retried")
  }

  @Test
  fun `test aliveness check does not shut the bot down when service is unavailable`(): Unit = runBlocking {
    expectLogs {
      warn(channelUtilsLogger, count = 2)
      error(serviceLogger)
    }
    val service = createService(duplicateServiceConfig(serverPort).copy(startupMaxAttempts = 3))
    val jda = mockk<JDA>(relaxed = true)
    simulateServerUnavailable()

    val compressSize = service.checkServerAliveness(readyEvent(jda))

    assertNull(compressSize)
    verify(exactly = 0) { jda.shutdown() }
    verify(exactly = 0) { jda.shutdownNow() }
    assertEquals(3, duplicateService.requests.size, "startup probe retries while the service is down")
  }

  @Test
  fun `test aliveness check returns null when nothing listens on the port`(): Unit = runBlocking {
    expectLogs {
      warn(channelUtilsLogger, count = 1)
      error(serviceLogger)
    }
    val deadPort = serverPort
    grpcServer.stop()
    val service = createService(duplicateServiceConfig(deadPort).copy(startupMaxAttempts = 2))
    val jda = mockk<JDA>(relaxed = true)

    assertNull(service.checkServerAliveness(readyEvent(jda)))

    verify(exactly = 0) { jda.shutdown() }
  }

  @Test
  fun `test aliveness check recovers when service comes back`(): Unit = runBlocking {
    expectLogs {
      warn(channelUtilsLogger, count = 1)
      error(serviceLogger)
    }
    val service = createService(duplicateServiceConfig(serverPort).copy(startupMaxAttempts = 2))
    duplicateService.compressionSizeResponse = GetCompressionSizeResponse.newBuilder().setX(640).build()
    simulateServerUnavailable()
    assertNull(service.checkServerAliveness(readyEvent()))

    restoreServerNormalBehavior()

    assertEquals(CompressSize(640, null), service.checkServerAliveness(readyEvent()))
  }

  @Test
  fun `test aliveness check waits for service that starts up slowly`(): Unit = runBlocking {
    expectLogs {
      warn(channelUtilsLogger, count = 2)
    }
    val service = createService()
    duplicateService.unavailableCallsRemaining.set(2)

    assertNotNull(service.checkServerAliveness(readyEvent()))
  }

  @Test
  fun `test bot stays online and ignores images while service is unavailable`() {
    expectLogs {
      warn(channelUtilsLogger, count = 2)
      error(serviceLogger)
      warn(onlineCompareLogger, count = 2)
    }
    simulateServerUnavailable()

    val env = createEnvironment {
      createGuild("Test Guild") {
        withChannel("general")
        withChannel("duplicate-channel")
      }
    }

    val guildInfoConnector = getGuildInfoConnector()
    val testGuild = GuildResolver.resolve(env.jda, "Test Guild")
    val duplicateChannel = ChannelResolver.resolve(testGuild, "duplicate-channel")
    runBlocking { guildInfoConnector.setDuplicateInfo(testGuild.id, duplicateChannel.id) }
    val user = env.createUser("Test User", false)

    // TestJDA.shutdown() throws, so a bot that shuts itself down would fail right here
    env.sendMessage(
      "Test Guild", "general", user, "Image while service is down",
      listOf(createTestAttachment("down.jpg"))
    )
    env.awaitAll()

    assertTrue(
      duplicateService.requests.none { it is com.fvlaenix.duplicate.protobuf.AddImageRequest },
      "no images may be sent while the service is unavailable"
    )
    assertTrue(answerService.answers.isEmpty(), "nothing is reported while the feature is off")
  }
}
