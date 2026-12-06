-- Schema as the OLD code (Exposed 0.17.14 `SchemaUtils.create` in the connector constructors) created it on MySQL 8.0 with
-- default server settings. Captured with `SHOW CREATE TABLE` from a scratch MySQL container; it stands in for "the
-- schema that production already has" in the migration tests. Do not edit.
--
CREATE TABLE `AdventData` (
  `messageId` varchar(255) NOT NULL,
  `messageDescription` varchar(1023) NOT NULL,
  `guildPostId` varchar(255) NOT NULL,
  `channelPostId` varchar(255) NOT NULL,
  `epoch` bigint NOT NULL,
  `isRevealed` tinyint(1) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
;
CREATE TABLE `AuthorData` (
  `authorId` varchar(100) NOT NULL,
  `guildId` varchar(50) NOT NULL,
  `authorName` varchar(100) NOT NULL,
  UNIQUE KEY `AuthorData_authorId_guildId_unique` (`authorId`,`guildId`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
;
CREATE TABLE `CorrectAuthorMapping` (
  `from` varchar(255) NOT NULL,
  `to` varchar(255) NOT NULL,
  UNIQUE KEY `CorrectAuthorMapping_from_to_unique` (`from`,`to`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
;
CREATE TABLE `EmojiData` (
  `messageId` varchar(400) NOT NULL,
  `emojiId` varchar(100) NOT NULL,
  `authorId` varchar(100) NOT NULL,
  UNIQUE KEY `EmojiData_messageId_emojiId_authorId_unique` (`messageId`,`emojiId`,`authorId`),
  KEY `EmojiData_authorId` (`authorId`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
;
CREATE TABLE `GuildInfo` (
  `guildId` varchar(50) NOT NULL,
  `duplicateChannelInfo` varchar(100) DEFAULT NULL,
  `excludedChannelsIds` varchar(10000) NOT NULL,
  PRIMARY KEY (`guildId`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
;
CREATE TABLE `HallOfFameInfo` (
  `guildId` varchar(50) NOT NULL,
  `channelId` varchar(100) NOT NULL,
  `threshold` int NOT NULL,
  PRIMARY KEY (`guildId`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
;
CREATE TABLE `HallOfFameMessages` (
  `messageId` varchar(400) NOT NULL,
  `guildId` varchar(50) NOT NULL,
  `timestamp` bigint NOT NULL,
  `state` varchar(20) NOT NULL,
  `hofMessageId` varchar(400) DEFAULT NULL,
  `thresholdCrossDetectedAt` bigint NOT NULL,
  PRIMARY KEY (`messageId`),
  KEY `HallOfFameMessages_guildId` (`guildId`),
  KEY `HallOfFameMessages_timestamp` (`timestamp`),
  KEY `HallOfFameMessages_guildId_thresholdCrossDetectedAt` (`guildId`,`thresholdCrossDetectedAt`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
;
CREATE TABLE `ImageMapping` (
  `key` varchar(255) NOT NULL,
  `s3Path` varchar(1024) NOT NULL,
  PRIMARY KEY (`key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
;
CREATE TABLE `MessageData` (
  `messageId` varchar(400) NOT NULL,
  `guildId` varchar(100) DEFAULT NULL,
  `channelId` varchar(100) NOT NULL,
  `text` varchar(5000) NOT NULL,
  `url` varchar(300) NOT NULL,
  `authorId` varchar(100) NOT NULL,
  `epoch` bigint NOT NULL,
  PRIMARY KEY (`messageId`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
;
CREATE TABLE `MessageDependency` (
  `targetMessage` varchar(300) NOT NULL,
  `dependentMessage` varchar(300) NOT NULL,
  KEY `MessageDependency_targetMessage` (`targetMessage`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
;
CREATE TABLE `MessageDuplicateData` (
  `messageId` varchar(400) NOT NULL,
  `hasSource` tinyint(1) NOT NULL,
  `countImages` int NOT NULL,
  `messageProblems` varchar(5000) NOT NULL,
  PRIMARY KEY (`messageId`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
;
CREATE TABLE `MessageEmojiData` (
  `messageId` varchar(400) NOT NULL,
  `count` int NOT NULL,
  PRIMARY KEY (`messageId`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
;
