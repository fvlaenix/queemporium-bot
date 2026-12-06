package com.fvlaenix.queemporium.testing.fixture

import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.coroutine.TestCoroutineProvider
import com.fvlaenix.queemporium.koin.BotConfigBuilder
import com.fvlaenix.queemporium.mock.TestEnvironment
import com.fvlaenix.queemporium.testing.time.TimeController
import com.fvlaenix.queemporium.testing.time.VirtualClock
import com.fvlaenix.queemporium.testing.time.VirtualTimeController
import com.fvlaenix.queemporium.testing.trace.ScenarioTraceCollector
import org.koin.dsl.module
import org.koin.dsl.onClose

fun setupWithFixture(
  fixture: TestFixture,
  virtualClock: VirtualClock? = null,
  autoStart: Boolean = true,
  configureBuilder: (BotConfigBuilder) -> Unit = {}
): TestEnvironmentWithTime {
  // Capture fixture snapshot for tracing
  ScenarioTraceCollector.setFixtureSnapshot(fixture.toString())

  val testProvider = if (virtualClock != null) {
    TestCoroutineProvider(virtualClock)
  } else {
    TestCoroutineProvider()
  }

  setupBotKoinWithProvider(testProvider, virtualClock) {
    enableFeatures(*fixture.enabledFeatures.toTypedArray())
    withFeatureParams(fixture.featureParams)
    configureBuilder(this)
  }

  val builder = fixture.buildEnvironment(virtualClock, autoStart)
  val environment = builder.build()
  val timeController = virtualClock?.let { VirtualTimeController(it) }

  return builder.toTestEnvironmentWithTime(timeController, testProvider, environment)
}

fun setupBotKoinWithProvider(
  testProvider: TestCoroutineProvider,
  virtualClock: VirtualClock? = null,
  configBlock: BotConfigBuilder.() -> Unit
): org.koin.core.Koin {
  val configBuilder = com.fvlaenix.queemporium.koin.BotConfigBuilder()
  configBuilder.configBlock()

  val testConfigModule = module {
    single<BotCoroutineProvider> { testProvider } onClose { it?.close() }
    single<com.fvlaenix.queemporium.configuration.ApplicationConfig> { configBuilder.applicationConfig }
    single<com.fvlaenix.queemporium.configuration.DatabaseConfiguration> { configBuilder.databaseConfig }
    single<com.fvlaenix.queemporium.configuration.BotConfiguration> { configBuilder.botConfiguration }
    single<com.fvlaenix.queemporium.service.AnswerService> { configBuilder.answerService }
    if (virtualClock != null) {
      single<java.time.Clock> { virtualClock }
    } else {
      single<java.time.Clock> { java.time.Clock.systemUTC() }
    }
  }

  val koin = org.koin.core.context.GlobalContext.startKoin {
    allowOverride(true)
    modules(testConfigModule, com.fvlaenix.queemporium.features.SharedModules.databaseModule)
  }.koin

  com.fvlaenix.queemporium.features.FeatureLoader(koin, com.fvlaenix.queemporium.features.FeatureRegistry)
    .load(configBuilder.botConfiguration)

  return koin
}

data class TestEnvironmentWithTime(
  val environment: TestEnvironment,
  val timeController: TimeController?,
  val testProvider: TestCoroutineProvider,
  val userMap: Map<String, net.dv8tion.jda.api.entities.User> = emptyMap(),
  val storageForTests: MutableMap<String, Any> = mutableMapOf()
)

suspend fun TestEnvironmentWithTime.awaitAll() {
  if (timeController == null) {
    environment.awaitAll()
  } else {
    testProvider.awaitRegularJobs()
  }
}

fun setupWithFixtureAndModules(
  fixture: TestFixture,
  virtualClock: VirtualClock? = null,
  autoStart: Boolean = true,
  additionalModules: List<org.koin.core.module.Module> = emptyList(),
  configureBuilder: (BotConfigBuilder) -> Unit = {}
): TestEnvironmentWithTime {
  ScenarioTraceCollector.setFixtureSnapshot(fixture.toString())

  val testProvider = if (virtualClock != null) {
    TestCoroutineProvider(virtualClock)
  } else {
    TestCoroutineProvider()
  }

  val configBuilder = com.fvlaenix.queemporium.koin.BotConfigBuilder()
  configBuilder.enableFeatures(*fixture.enabledFeatures.toTypedArray())
  configBuilder.withFeatureParams(fixture.featureParams)
  configureBuilder(configBuilder)

  val testConfigModule = org.koin.dsl.module {
    single<BotCoroutineProvider> { testProvider } onClose { it?.close() }
    single<com.fvlaenix.queemporium.configuration.ApplicationConfig> { configBuilder.applicationConfig }
    single<com.fvlaenix.queemporium.configuration.DatabaseConfiguration> { configBuilder.databaseConfig }
    single<com.fvlaenix.queemporium.configuration.BotConfiguration> { configBuilder.botConfiguration }
    single<com.fvlaenix.queemporium.service.AnswerService> { configBuilder.answerService }
    if (virtualClock != null) {
      single<java.time.Clock> { virtualClock }
    } else {
      single<java.time.Clock> { java.time.Clock.systemUTC() }
    }
  }

  val koin = org.koin.core.context.GlobalContext.startKoin {
    allowOverride(true)
    modules(testConfigModule, com.fvlaenix.queemporium.features.SharedModules.databaseModule)
  }.koin

  if (additionalModules.isNotEmpty()) {
    koin.loadModules(additionalModules)
  }

  com.fvlaenix.queemporium.features.FeatureLoader(koin, com.fvlaenix.queemporium.features.FeatureRegistry)
    .load(configBuilder.botConfiguration)

  val builder = fixture.buildEnvironment(virtualClock, autoStart)
  val environment = builder.build()
  val timeController = virtualClock?.let { VirtualTimeController(it) }

  return builder.toTestEnvironmentWithTime(timeController, testProvider, environment)
}
