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
    "BROKEN_STATUS",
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

  /**
   * 服务端尚未给出可信结论（还在算，或算出的结果自相矛盾）。
   *
   * <p>比 {@link #isPending} 多两类：{@code BROKEN_STATUS} 表示
   * merge_status 仍是 cannot_be_merged、但冲突检查说没有冲突（GitLab 17 起）——
   * 这是 merge ref 没重建完的陈旧态，重算后会自己变成 MERGEABLE；
   * {@code PREPARING} / {@code APPROVALS_SYNCING} 是合并前的准备阶段。</p>
   *
   * <p>这三类都值得退避重试；而 CI 未过、未批准、草稿这类是稳定结论，重试无意义。</p>
   */
  public static boolean isUnsettled(String raw) {
    String v = normalized(raw);
    return "CHECKING".equals(v) || "UNCHECKED".equals(v)
        || "BROKEN_STATUS".equals(v) || "PREPARING".equals(v)
        || "APPROVALS_SYNCING".equals(v);
  }

  /**
   * 本地解决冲突并推送后，可合并性是否还有可能变（值得再刷一次）。
   *
   * <p>推送后 GitLab 需要重建 merge ref 才算得完，这期间可能继续返回<i>旧的</i>
   * {@code CONFLICT}，所以不能只认 {@code CHECKING}。空值表示服务端没返回该字段
   * （老版本），只能靠 {@code mergeable} 判断，也值得再看一眼。</p>
   *
   * <p>与此无关的状态（CI 未过、草稿、未批准、讨论未解决等）返回 false：
   * 它们不会因为推送一个 merge commit 而改变，反复重取只是浪费请求。</p>
   */
  public static boolean mayChangeAfterConflictFix(String raw) {
    String v = normalized(raw);
    return v == null || "CONFLICT".equals(v) || isUnsettled(raw);
  }

  /** 可直接合并。 */
  public static boolean isMergeable(String raw) {
    return "MERGEABLE".equals(normalized(raw));
  }

  /**
   * 实际能否合并：以 detailedMergeStatus 为准，老服务端没有该字段时才回退布尔值。
   *
   * <p>实测日志出现过 {@code mergeable=false} 但 {@code detailed=MERGEABLE} 的同一次响应
   * （新建 MR 后立刻查询）：布尔来自库里滞后的 merge_status，detailed 是现算的结论。
   * 只要服务端给了 detailed，就只看它——{@code MERGEABLE} 之外一律不可合并。</p>
   */
  public static boolean effectiveMergeable(String detailed, boolean mergeableFallback) {
    return normalized(detailed) == null ? mergeableFallback : isMergeable(detailed);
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
