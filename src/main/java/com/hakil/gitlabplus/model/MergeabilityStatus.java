package com.hakil.gitlabplus.model;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * GitLab GraphQL {@code DetailedMergeStatus} 枚举判定。
 *
 * <p>GitLab 对外返回大写枚举名（如 {@code CHECKING}、{@code CONFLICT}、{@code MERGEABLE}），
 * 计算中只有 {@code CHECKING} / {@code UNCHECKED} 两种，冲突是单数 {@code CONFLICT}。
 * 取值来源：GitLab `Types::MergeRequests::DetailedMergeStatusEnum`。</p>
 */
public final class MergeabilityStatus {

  /** 不可变的大写枚举取值集合，来源同上。 */
  private static final Set<String> KNOWN = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
    "UNCHECKED",
    "CHECKING",
    "MERGEABLE",
    "COMMITS_STATUS",
    "CI_MUST_PASS",
    "CI_STILL_RUNNING",
    "DISCUSSIONS_NOT_RESOLVED",
    "DRAFT_STATUS",
    "NOT_OPEN",
    "NOT_APPROVED",
    "BLOCKED_STATUS",
    "EXTERNAL_STATUS_CHECKS",
    "PREPARING",
    "JIRA_ASSOCIATION",
    "CONFLICT",
    "NEED_REBASE",
    "APPROVALS_SYNCING",
    "LOCKED_PATHS",
    "LOCKED_LFS_FILES",
    "MERGE_TIME",
    "SECURITY_POLICIES_VIOLATIONS",
    "TITLE_NOT_MATCHING"
  )));

  private MergeabilityStatus() {
  }

  /** 正在计算可合并性（GitLab 尚未给出最终结论）。 */
  public static boolean isPending(String raw) {
    String v = normalized(raw);
    return "CHECKING".equals(v) || "UNCHECKED".equals(v);
  }

  /** 源/目标分支存在冲突。 */
  public static boolean isConflict(String raw) {
    return "CONFLICT".equals(normalized(raw));
  }

  /** 可直接合并。 */
  public static boolean isMergeable(String raw) {
    return "MERGEABLE".equals(normalized(raw));
  }

  /** i18n key，如 {@code mergeability.status.checking}；raw 为空时返回 null。 */
  public static String resourceKey(String raw) {
    if (raw == null || raw.trim().isEmpty()) {
      return null;
    }
    return "mergeability.status." + raw.trim().toLowerCase(Locale.ROOT);
  }

  /** 全部已知枚举取值（大写，不可变）。 */
  public static Set<String> knownValues() {
    return KNOWN;
  }

  /** 展示用大写取值；raw 为空时返回空串。 */
  public static String displayValue(String raw) {
    if (raw == null || raw.trim().isEmpty()) {
      return "";
    }
    return raw.trim().toUpperCase(Locale.ROOT);
  }

  private static String normalized(String raw) {
    if (raw == null) {
      return null;
    }
    String v = raw.trim();
    return v.isEmpty() ? null : v.toUpperCase(Locale.ROOT);
  }
}
