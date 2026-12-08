package com.fms.initialbalance;

/** 原年度状态行中的首次迁移身份与当前草稿。 */
record InitialBalanceFirstMigrationRow(int year, Long migrationId, Long revision, String state, String basisJson) {}
