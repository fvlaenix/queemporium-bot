package com.fvlaenix.queemporium.grpc

import com.fvlaenix.duplicate.protobuf.DuplicateImagesServiceGrpcKt
import com.fvlaenix.queemporium.configuration.DatabaseConfiguration
import com.fvlaenix.queemporium.configuration.DuplicateImageServiceConfig
import com.fvlaenix.queemporium.database.GuildInfoConnector
import com.fvlaenix.queemporium.koin.BaseKoinTest
import com.fvlaenix.queemporium.service.DuplicateImageService
import com.fvlaenix.queemporium.service.DuplicateImageServiceImpl
import com.fvlaenix.queemporium.service.MockAnswerService
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.koin.core.Koin
import org.koin.dsl.module
import org.koin.dsl.onClose
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Base abstract class for gRPC services integration testing.
 * Extends BaseKoinTest and provides setup for test gRPC server and test services.
 */
abstract class BaseGrpcTest : BaseKoinTest() {
  private val logger = Logger.getLogger(BaseGrpcTest::class.java.name)

  // Test gRPC server
  protected lateinit var grpcServer: TestGrpcServer

  // Test services
  protected lateinit var duplicateService: TestDuplicateImagesService

  // Port on which the test server runs
  protected var serverPort: Int = 0

  // Koin for service access
  protected lateinit var koin: Koin

  // gRPC test client
  protected lateinit var duplicateImagesClient: DuplicateImagesServiceGrpcKt.DuplicateImagesServiceCoroutineStub
  protected lateinit var clientChannel: ManagedChannel

  // Mock answer service for verification
  protected lateinit var answerService: MockAnswerService

  /**
   * Returns the list of feature keys to be enabled for testing.
   * Should be overridden by subclasses to specify which features to test.
   */
  protected open fun getFeaturesForTest(): Array<String> {
    return emptyArray()
  }

  /**
   * Client config for the test server. Backoffs are short so that tests exercising retries stay fast.
   */
  protected open fun duplicateServiceConfig(port: Int) = DuplicateImageServiceConfig(
    hostname = "localhost",
    port = port,
    initialBackoffMs = 10,
    maxBackoffMs = 50
  )

  /**
   * Sets up test environment before each test.
   */
  @BeforeEach
  fun setupGrpcServer() {
    logger.log(Level.INFO, "Setting up test gRPC server")

    // Create a mock answer service
    answerService = MockAnswerService()

    // Initialize test services
    duplicateService = TestDuplicateImagesService()

    // Start server
    grpcServer = TestGrpcServer()
    grpcServer.registerService(duplicateService)
    serverPort = grpcServer.start()

    logger.log(Level.INFO, "Test gRPC server started on port $serverPort")

    // Create client channel for direct API calls
    clientChannel = ManagedChannelBuilder.forAddress("localhost", serverPort)
      .usePlaintext()
      .build()

    duplicateImagesClient = DuplicateImagesServiceGrpcKt
      .DuplicateImagesServiceCoroutineStub(clientChannel)

    // Configure Koin with the commands for this test
    koin = setupBotKoinWithGrpc(serverPort)

    // Register the answer service with Koin
    koin.loadModules(listOf(module {
      single { answerService }
    }))
  }

  /**
   * Releases resources after each test.
   */
  @AfterEach
  fun tearDownGrpcServer() {
    logger.log(Level.INFO, "Shutting down test gRPC server")

    // Close client channel
    if (::clientChannel.isInitialized) {
      clientChannel.shutdown()
    }

    // Stop server
    if (::grpcServer.isInitialized) {
      grpcServer.stop()
    }
  }

  /**
   * Configures Koin to use test gRPC server.
   *
   * @param port Port on which the test server runs
   * @return Configured Koin instance
   */
  private fun setupBotKoinWithGrpc(port: Int): Koin {
    // Create DuplicateImageServiceConfig for test server
    val serviceConfig = duplicateServiceConfig(port)

    // Setup Koin with bot configuration and enable features for this test
    val botKoin = setupBotKoin {
      this.answerService = this@BaseGrpcTest.answerService

      // Enable the features specified by the test
      enableFeatures(*getFeaturesForTest())

      // Other settings if needed
    }

    // Register the gRPC configuration and service
    botKoin.loadModules(listOf(module {
      single { serviceConfig }
      single<DuplicateImageService> {
        DuplicateImageServiceImpl(get())
      } onClose { (it as? AutoCloseable)?.close() }
    }))

    return botKoin
  }

  /**
   * Returns connector for working with guild information.
   */
  protected fun getGuildInfoConnector(): GuildInfoConnector {
    val databaseConfig = koin.get<DatabaseConfiguration>()
    return org.koin.core.context.GlobalContext.get().get<GuildInfoConnector>()
  }

  /**
   * Simulates server unavailability.
   */
  protected fun simulateServerUnavailable() {
    duplicateService.simulateUnavailable = true
  }

  /**
   * Simulates server timeout.
   *
   * @param timeoutMs Timeout in milliseconds
   */
  protected fun simulateServerTimeout(timeoutMs: Long = 10000) {
    duplicateService.simulateTimeout = true
    duplicateService.timeoutDuration = timeoutMs
  }

  /**
   * Restores normal server behavior.
   */
  protected fun restoreServerNormalBehavior() {
    duplicateService.simulateUnavailable = false
    duplicateService.simulateTimeout = false
  }
}
