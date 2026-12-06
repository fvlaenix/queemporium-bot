package com.fvlaenix.queemporium.metrics

import com.fvlaenix.queemporium.configuration.MetricsConfiguration
import com.fvlaenix.queemporium.testing.log.LogLevelTestExtension
import com.fvlaenix.queemporium.testing.log.expectLogs
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import java.net.ServerSocket
import kotlin.test.assertNull

@ExtendWith(LogLevelTestExtension::class)
class MetricsServerPortTakenTest {
  @Test
  fun `a port that is taken is logged and does not break the bot`() {
    expectLogs {
      error(
        "com.fvlaenix.queemporium.metrics.MetricsServer",
        count = 1,
        messageContains = "Can't start the metrics endpoint"
      )
    }
    ServerSocket(0).use { taken ->
      val server = MetricsServer(MetricsConfiguration(port = taken.localPort, bindAddress = "0.0.0.0"))
      try {
        server.start()
        assertNull(server.port, "nothing is listening")
      } finally {
        server.close()
      }
    }
  }
}
