package com.fvlaenix.queemporium.configuration

data class S3Configuration(
  val accessKey: String,
  val secretKey: String,
  val region: String,
  val bucketName: String
) {
  companion object {
    /**
     * Loads the S3 config from the `.properties` file (path from the application config, or the `/s3.properties`
     * resource). Each value can be overridden by an environment variable (see [ConfigEnv]).
     */
    fun load(applicationConfig: ApplicationConfig, env: Map<String, String> = System.getenv()): S3Configuration {
      val stream = ConfigFiles.open(applicationConfig.s3PropertiesPath, "/s3.properties", "S3")
      val source = ConfigSource.fromStream(stream, env)
      return S3Configuration(
        accessKey = source.requireString("accessKey", ConfigEnv.S3_ACCESS_KEY),
        secretKey = source.requireString("secretKey", ConfigEnv.S3_SECRET_KEY),
        region = source.requireString("region", ConfigEnv.S3_REGION),
        bucketName = source.requireString("bucketName", ConfigEnv.S3_BUCKET_NAME)
      )
    }
  }
}
