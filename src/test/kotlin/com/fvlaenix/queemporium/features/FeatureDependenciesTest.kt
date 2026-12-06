package com.fvlaenix.queemporium.features

import com.fvlaenix.queemporium.commands.MessagesStoreCommand
import com.fvlaenix.queemporium.commands.duplicate.OnlinePictureCompare
import com.fvlaenix.queemporium.commands.emoji.OnlineEmojiesStoreCommand
import com.fvlaenix.queemporium.commands.halloffame.HallOfFameService
import com.fvlaenix.queemporium.configuration.ApplicationConfig
import com.fvlaenix.queemporium.configuration.BotConfiguration
import com.fvlaenix.queemporium.configuration.DatabaseConfiguration
import com.fvlaenix.queemporium.configuration.FeatureToggle
import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.coroutine.TestCoroutineProvider
import com.fvlaenix.queemporium.koin.createInMemoryDatabaseConfig
import com.fvlaenix.queemporium.service.AnswerService
import com.fvlaenix.queemporium.service.DuplicateImageService
import com.fvlaenix.queemporium.service.MessageEventStream
import com.fvlaenix.queemporium.service.S3FileService
import com.fvlaenix.queemporium.service.SearchService
import io.mockk.mockk
import net.dv8tion.jda.api.hooks.ListenerAdapter
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.koin.core.Koin
import org.koin.core.context.GlobalContext
import org.koin.dsl.module
import java.time.Clock
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FeatureDependenciesTest {

  @AfterEach
  fun tearDown() {
    GlobalContext.stopKoin()
  }

  /** Core services as the host provides them, plus stubs for the services of external systems. */
  private fun startKoin(): Koin = GlobalContext.startKoin {
    modules(module {
      single<BotCoroutineProvider> { TestCoroutineProvider() }
      single<ApplicationConfig> { mockk(relaxed = true) }
      single<DatabaseConfiguration> { createInMemoryDatabaseConfig() }
      single<AnswerService> { mockk(relaxed = true) }
      single<Clock> { Clock.systemUTC() }
      single<DuplicateImageService> { mockk(relaxed = true) }
      single<SearchService> { mockk(relaxed = true) }
      single<S3FileService> { mockk(relaxed = true) }
    })
  }.koin

  private fun configOf(vararg keys: String) = BotConfiguration(
    token = "test-token",
    features = keys.associateWith { FeatureToggle(enabled = true) }
  )

  private fun load(koin: Koin, config: BotConfiguration) = FeatureLoader(koin, FeatureRegistry).load(config)

  private val featuresDependingOnMessagesStore = listOf(
    FeatureKeys.DEPENDENT_DELETER,
    FeatureKeys.UPLOAD_PICTURES,
    FeatureKeys.REVENGE_PICTURES,
    FeatureKeys.ONLINE_COMPARE,
    FeatureKeys.ONLINE_EMOJI,
    FeatureKeys.LONG_TERM_EMOJI
  )

  @Test
  fun `registry declares messages-store for every feature that reads the message stream`() {
    val declared = FeatureRegistry.definitions.values
      .filter { FeatureKeys.MESSAGES_STORE in it.dependsOn }
      .map { it.key }
    assertEquals(featuresDependingOnMessagesStore.sorted(), declared.sorted())
  }

  @Test
  fun `registry dependencies point to registered features and do not form a cycle`() {
    FeatureRegistry.definitions.values.forEach { definition ->
      (definition.dependsOn + definition.optionalDependsOn).forEach { dependency ->
        assertTrue(dependency in FeatureRegistry.definitions, "${definition.key} refers to unknown feature $dependency")
        assertTrue(dependency != definition.key, "${definition.key} depends on itself")
      }
    }
    // Throws on a cycle or a missing dependency
    FeatureDependencies.resolveLoadOrder(FeatureRegistry.definitions)
  }

  @Test
  fun `feature without its dependency fails with an explicit error`() {
    featuresDependingOnMessagesStore.forEach { key ->
      GlobalContext.stopKoin()
      val koin = startKoin()

      val error = assertThrows<FeatureDependencyException>("feature $key must not start without messages-store") {
        load(koin, configOf(key))
      }

      assertTrue(
        "feature '$key' requires feature '${FeatureKeys.MESSAGES_STORE}'" in error.message!!,
        "unexpected message: ${error.message}"
      )
    }
  }

  @Test
  fun `error lists every missing dependency and nothing is loaded`() {
    val koin = startKoin()

    val error = assertThrows<FeatureDependencyException> {
      load(koin, configOf(FeatureKeys.ONLINE_COMPARE, FeatureKeys.DEPENDENT_DELETER, FeatureKeys.PING))
    }

    val message = error.message!!
    assertTrue("'${FeatureKeys.ONLINE_COMPARE}' requires feature '${FeatureKeys.MESSAGES_STORE}'" in message, message)
    assertTrue(
      "'${FeatureKeys.DEPENDENT_DELETER}' requires feature '${FeatureKeys.MESSAGES_STORE}'" in message,
      message
    )
    assertTrue(koin.getAll<ListenerAdapter>().isEmpty(), "no module may be loaded after a dependency error")
  }

  @Test
  fun `disabled dependency counts as missing`() {
    val koin = startKoin()
    val config = BotConfiguration(
      token = "test-token",
      features = mapOf(
        FeatureKeys.MESSAGES_STORE to FeatureToggle(enabled = false),
        FeatureKeys.DEPENDENT_DELETER to FeatureToggle(enabled = true)
      )
    )

    val error = assertThrows<FeatureDependencyException> { load(koin, config) }

    assertTrue("requires feature '${FeatureKeys.MESSAGES_STORE}'" in error.message!!)
  }

  @Test
  fun `feature with its dependency starts and shares one message event stream`() {
    val koin = startKoin()

    val loaded = load(
      koin,
      configOf(FeatureKeys.MESSAGES_STORE, FeatureKeys.ONLINE_COMPARE, FeatureKeys.DEPENDENT_DELETER)
    )

    assertEquals(3, loaded.keys.size)
    val listeners = koin.getAll<ListenerAdapter>()
    assertEquals(3, listeners.size)
    assertEquals(1, listeners.count { it is MessagesStoreCommand })
    assertEquals(1, listeners.count { it is OnlinePictureCompare })
    // Dependent commands get the stream from DI; there is exactly one for the whole bot
    assertSame(koin.get<MessageEventStream>(), koin.get<MessageEventStream>())
  }

  @Test
  fun `dependencies are loaded before dependents regardless of config order`() {
    val koin = startKoin()

    val loaded = load(
      koin,
      configOf(FeatureKeys.ONLINE_COMPARE, FeatureKeys.PING, FeatureKeys.DEPENDENT_DELETER, FeatureKeys.MESSAGES_STORE)
    )

    assertEquals(
      listOf(FeatureKeys.MESSAGES_STORE, FeatureKeys.ONLINE_COMPARE, FeatureKeys.PING, FeatureKeys.DEPENDENT_DELETER),
      loaded.keys
    )
  }

  @Test
  fun `all features enabled together start and create every listener`() {
    val koin = startKoin()

    val loaded = load(koin, configOf(*FeatureRegistry.definitions.keys.toTypedArray()))

    assertEquals(FeatureRegistry.definitions.size, loaded.keys.size)
    assertEquals(FeatureRegistry.definitions.keys, loaded.keys.toSet())
    // Creating every listener resolves every dependency from Koin
    val listeners = koin.getAll<ListenerAdapter>()
    assertEquals(FeatureRegistry.definitions.size, listeners.size)
    FeatureRegistry.definitions.values.forEach { definition ->
      definition.dependsOn.forEach { dependency ->
        assertTrue(
          loaded.keys.indexOf(dependency) < loaded.keys.indexOf(definition.key),
          "$dependency must be loaded before ${definition.key}"
        )
      }
    }
  }

  @Test
  fun `online emoji store works without hall of fame and uses it when enabled`() {
    val withoutHallOfFame = startKoin()
    load(withoutHallOfFame, configOf(FeatureKeys.MESSAGES_STORE, FeatureKeys.ONLINE_EMOJI))
    assertNull(hallOfFameServiceOf(withoutHallOfFame.get<OnlineEmojiesStoreCommand>()))

    GlobalContext.stopKoin()
    val withHallOfFame = startKoin()
    load(withHallOfFame, configOf(FeatureKeys.MESSAGES_STORE, FeatureKeys.ONLINE_EMOJI, FeatureKeys.HALL_OF_FAME))
    assertNotNull(hallOfFameServiceOf(withHallOfFame.get<OnlineEmojiesStoreCommand>()))
    assertSame(
      withHallOfFame.get<HallOfFameService>(),
      hallOfFameServiceOf(withHallOfFame.get<OnlineEmojiesStoreCommand>())
    )
  }

  private fun hallOfFameServiceOf(command: OnlineEmojiesStoreCommand): HallOfFameService? {
    val field = OnlineEmojiesStoreCommand::class.java.getDeclaredField("hallOfFameService")
    field.isAccessible = true
    return field.get(command) as HallOfFameService?
  }

  @Test
  fun `resolve load order puts dependencies first and keeps config order otherwise`() {
    val noop: FeatureModuleBuilder = { emptyList() }
    fun feature(key: String, vararg dependsOn: String) =
      key to FeatureDefinition(key, dependsOn = dependsOn.toList(), modules = noop)
    val enabled = linkedMapOf(feature("a", "c"), feature("b"), feature("c", "d"), feature("d"))

    assertEquals(listOf("d", "c", "a", "b"), FeatureDependencies.resolveLoadOrder(enabled))
  }

  @Test
  fun `resolve load order reports a cycle`() {
    val noop: FeatureModuleBuilder = { emptyList() }
    val enabled = linkedMapOf(
      "a" to FeatureDefinition("a", dependsOn = listOf("b"), modules = noop),
      "b" to FeatureDefinition("b", dependsOn = listOf("a"), modules = noop)
    )

    val error = assertThrows<FeatureDependencyException> { FeatureDependencies.resolveLoadOrder(enabled) }

    assertTrue("a -> b -> a" in error.message!!, error.message)
  }
}
