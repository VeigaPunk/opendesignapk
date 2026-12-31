package com.opdapk.core.connect

import org.junit.Assert.assertEquals
import org.junit.Test

class GhRulesTest {
    private fun kind(line: String): String = when (GhRules.verdict(line.split(' ').filter { it.isNotEmpty() })) {
        GhVerdict.Reads -> "reads"
        GhVerdict.Writes -> "writes"
        is GhVerdict.Refused -> "refused"
    }

    private fun all(expected: String, vararg lines: String) = lines.forEach { assertEquals(it, expected, kind(it)) }

    @Test fun looking() = all(
        "reads", "--version", "repo view a/b", "repo list --limit 5", "issue list -R a/b", "pr checks 3 -R a/b", "pr diff 3 -R a/b", "run view 9 --log-failed -R a/b",
        "search repos landing --limit 3", "api repos/a/b", "api /repos/a/b", "api repos/a/b --jq .environment", "run list -w build.yml", "repo view a/b --json name -q .name", "repo", "api user --jq .login", "api -X GET search/issues", "api https://api.github.com/user", "issue create --help",
    )

    @Test fun changing() = all(
        "writes", "repo create a/b --private", "repo delete a/b --yes", "issue create -R a/b --title x --body y", "pr merge 3 -R a/b", "pr comment 3 --body x", "release create v1 -R a/b",
        "workflow run x.yml", "api -X DELETE repos/a/b", "api --method=PATCH repos/a/b", "api -XPOST repos/a/b/issues", "api repos/a/b/issues -f title=x", "api graphql -F query=x",
        "api user -ftitle=x", "variable set A --body b", "label create x", "api repos/a/b -X GET -X DELETE",
    )

    @Test fun never() = all(
        "refused", "", "auth token", "auth status --show-token", "alias set x y", "extension install a/b", "config set editor vi", "secret set A", "ssh-key add x", "codespace ssh",
        "repo clone a/b", "pr checkout 3", "-R a/b pr list", "issue create --body-file /data/x", "issue create --body-file=/data/x", "api user --input /data/x", "api user -F body=@/data/x",
        "api user --field body=@/data/x", "api user -Fbody=@/data/x", "api https://example.com/x", "api user --hostname example.com", "pr view 3 --web", "release download v1 --dir /data", "gist create /data/x",
        "release upload v1 /data/x", "issue create -F /data/x", "run download 4", "repo create x --source .", "release create v1 -F notes.md",
        "something new", "release create v1 /data/x", "issue create -dF/data/x", "issue comment 3 --attach x.png", "api user --jq env.GH_TOKEN", "api user -q env", "api user --jq=\$ENV.GH_TOKEN",
        "repo view a/b --json name -q env", "api user -iF body=@x", "api user -if title=x", "api user @/data/x", "pr create --editor", "api https://example.com/?a=b", "--version x",
    )
}
