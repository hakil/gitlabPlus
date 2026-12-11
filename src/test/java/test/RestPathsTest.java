package test;

import com.hakil.gitlabplus.api.RestPaths;
import org.junit.jupiter.api.Test;

/**
 * REST 路径形状自测。
 *
 * <p>重点是 {@code with_merge_status_recheck}：参数名拼错时 GitLab 不会报错，只是忽略它并
 * 返回旧的 merge_status —— 表现就是「推送后怎么刷都是旧状态」，属于不报错但明显不对的坑，
 * 必须用断言锁住。</p>
 */
class RestPathsTest extends SuiteTestSupport {

  @Test
  void mergeRequestPaths() {
    TestAssert.eq("单 MR 路径",
                  "/api/v4/projects/a%2Fb/merge_requests/7",
                  RestPaths.mergeRequest("a/b", "7"));
    TestAssert.eq("单 MR 路径不带 query",
                  false,
                  RestPaths.mergeRequest("a/b", "7").contains("?"));
    TestAssert.eq("重算路径",
                  "/api/v4/projects/a%2Fb/merge_requests/7?with_merge_status_recheck=true",
                  RestPaths.mergeRequestRecheck("a/b", "7"));
    TestAssert.isTrue("重算参数名正确",
                      RestPaths.mergeRequestRecheck("a/b", "7").contains("with_merge_status_recheck=true"));
    TestAssert.eq("多级分组编码",
                  "/api/v4/projects/g%2Fsub%2Fproj/merge_requests/12?with_merge_status_recheck=true",
                  RestPaths.mergeRequestRecheck("g/sub/proj", "12"));
  }
}
