package com.fvlaenix.queemporium.configuration

data class ApplicationConfig(
  val databasePropertiesPath: String?,
  val botPropertiesPath: String?,
  val searchPropertiesPath: String?,
  val duplicateImagePropertiesPath: String?,
  val s3PropertiesPath: String?,
  val metrics: MetricsConfiguration = MetricsConfiguration()
) {
  companion object {
    /**
     * Loads the master config: the file from `APP_CONFIG_PATH` if set, otherwise the `/application.properties` resource,
     * otherwise an empty one. Each `*.properties.path` key can additionally be overridden by an environment variable
     * (see [ConfigEnv]).
     */
    fun load(env: Map<String, String> = System.getenv()): ApplicationConfig {
      val masterPath = env[ConfigEnv.APP_CONFIG_PATH]?.takeIf { it.isNotBlank() }
      val stream = ConfigFiles.open(masterPath, "/application.properties", "master")
      val source = ConfigSource.fromStream(stream, env)

      return ApplicationConfig(
        databasePropertiesPath = source.string("database.properties.path", ConfigEnv.DATABASE_PROPERTIES_PATH),
        botPropertiesPath = source.string("bot.properties.path", ConfigEnv.BOT_PROPERTIES_PATH),
        searchPropertiesPath = source.string("search.properties.path", ConfigEnv.SEARCH_PROPERTIES_PATH),
        duplicateImagePropertiesPath = source.string(
          "duplicate.image.properties.path", ConfigEnv.DUPLICATE_IMAGE_PROPERTIES_PATH
        ),
        s3PropertiesPath = source.string("s3.properties.path", ConfigEnv.S3_PROPERTIES_PATH),
        metrics = MetricsConfiguration.from(source)
      )
    }
  }
}
