import com.fvlaenix.queemporium.DiscordBot
import com.fvlaenix.queemporium.configuration.ApplicationConfig
import com.fvlaenix.queemporium.configuration.BotConfiguration
import com.fvlaenix.queemporium.coroutine.BotCoroutineProvider
import com.fvlaenix.queemporium.di.applicationConfigModule
import com.fvlaenix.queemporium.di.botConfigModule
import com.fvlaenix.queemporium.di.coreServiceModule
import com.fvlaenix.queemporium.features.FeatureLoader
import com.fvlaenix.queemporium.metrics.MetricsServer
import com.fvlaenix.queemporium.metrics.bindCoroutinePools
import com.fvlaenix.queemporium.metrics.metricsModule
import com.fvlaenix.queemporium.utils.Logging
import org.koin.core.context.GlobalContext.startKoin
import org.koin.core.context.GlobalContext.stopKoin
import org.slf4j.bridge.SLF4JBridgeHandler

class LaunchBot

fun main() {
  // Route libraries that log through JUL (e.g. gRPC) into SLF4J/logback
  SLF4JBridgeHandler.removeHandlersForRootLogger()
  SLF4JBridgeHandler.install()

  val launchBotLog = Logging.getLogger(LaunchBot::class.java)

  launchBotLog.info("Starting Koin")
  val koin = startKoin {
    allowOverride(false)
    modules(
      applicationConfigModule,
      botConfigModule,
      coreServiceModule,
      metricsModule
    )
  }.koin

  // Closes singletons with onClose handlers, e.g. the gRPC channel to duplicate-images
  Runtime.getRuntime().addShutdownHook(Thread({ stopKoin() }, "koin-shutdown"))

  // Before the features: Flyway and the connection pool record their metrics while the database module loads.
  // The server is closed together with Koin by the shutdown hook above.
  if (koin.get<ApplicationConfig>().metrics.enabled) {
    koin.get<MetricsServer>().start().bindCoroutinePools(koin.get<BotCoroutineProvider>())
  } else {
    launchBotLog.info("Metrics endpoint is disabled")
  }

  launchBotLog.info("Loading feature modules")
  val botConfiguration = koin.get<BotConfiguration>()
  FeatureLoader(koin).load(botConfiguration)

  launchBotLog.info("Create bot")
  val listeners = koin.getAll<net.dv8tion.jda.api.hooks.ListenerAdapter>()
  val bot = DiscordBot(botConfiguration.token, listeners)
  bot.run()
}