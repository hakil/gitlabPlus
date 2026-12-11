package com.hakil.gitlabplus.git;

/**
 * 本地解决 GitLab merge request 冲突时，合入哪一侧分支。
 */
public enum MergeDirection {

  /** 目标分支合入源分支；MR 继续由 GitLab 正常合并。 */
  TARGET_INTO_SOURCE("目标分支合入源分支", "settings.mergeDirection.targetIntoSource"),
  /** 源分支合入目标分支；需要目标分支允许直接推送。 */
  SOURCE_INTO_TARGET("源分支合入目标分支", "settings.mergeDirection.sourceIntoTarget");

  private final String description;
  private final String labelKey;

  MergeDirection(String description, String labelKey) {
    this.description = description;
    this.labelKey = labelKey;
  }

  /** 返回该合并方向的中文语义描述。 */
  public String getDescription() {
    return description;
  }

  public String labelKey() {
    return labelKey;
  }

  /** 缺失或损坏的配置按兼容默认值处理：目标分支合入源分支。 */
  public static MergeDirection fromConfig(String value) {
    if (value == null || value.isBlank()) {
      return TARGET_INTO_SOURCE;
    }
    try {
      return valueOf(value);
    }
    catch (IllegalArgumentException ignored) {
      return TARGET_INTO_SOURCE;
    }
  }
}
