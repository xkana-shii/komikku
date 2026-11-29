package tachiyomi.data.release

import android.os.Build
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.parseAs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import tachiyomi.domain.release.interactor.GetApplicationRelease
import tachiyomi.domain.release.model.Release
import tachiyomi.domain.release.service.ReleaseService

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ReleaseServiceImpl(
    private val networkService: NetworkHelper,
    private val json: Json,
) : ReleaseService {

    override suspend fun latest(arguments: GetApplicationRelease.Arguments): Release? {
        val release = withContext(Dispatchers.IO) {
            with(json) {
                networkService.client
                    .newCall(GET("https://api.github.com/repos/${arguments.repository}/releases/latest"))
                    .awaitSuccess()
                    .parseAs<GithubRelease>()
            }
        }

        // KUN -->
        val asset = getMatchingAsset(release = release, isFoss = arguments.isFoss) ?: return null
        // KUN <--

        return Release(
            version = release.version,
            info = release.info.substringBeforeLast("<!-->").replace(gitHubUsernameMentionRegex) { mention ->
                "[${mention.value}](https://github.com/${mention.value.substring(1)})"
            },
            releaseLink = release.releaseLink,
            // KUN -->
            downloadLink = asset.downloadLink,
            digest = asset.digest,
            // KUN <--
        )
    }

    // KMK -->
    override suspend fun releaseNotes(arguments: GetApplicationRelease.Arguments): List<Release> {
        return with(json) {
            networkService.client
                .newCall(GET("https://api.github.com/repos/${arguments.repository}/releases"))
                .awaitSuccess()
                .parseAs<List<GithubRelease>>()
                .mapNotNull { release ->
                    // KUN -->
                    val asset = getMatchingAsset(release = release, isFoss = arguments.isFoss) ?: return@mapNotNull null
                    // KUN <--

                    Release(
                        version = release.version,
                        info = release.info.replace(gitHubUsernameMentionRegex) { mention ->
                            "[${mention.value}](https://github.com/${mention.value.substring(1)})"
                        }
                            .substringBeforeLast("<!-->")
                            // KMK -->
                            .replace(getHubDownloadBadgeRegex, "")
                            .replace(gitHubCommitsCompareRegex) { matchResult ->
                                val owner = matchResult.groups["owner"]!!.value
                                val repo = matchResult.groups["repo"]!!.value
                                val from = matchResult.groups["from"]!!.value
                                val to = matchResult.groups["to"]!!.value
                                "[$owner/$repo@$from...$to](https://github.com/$owner/$repo/compare/$from...$to)"
                            },
                        // KMK <--
                        releaseLink = release.releaseLink,
                        // KUN -->
                        downloadLink = asset.downloadLink,
                        digest = asset.digest,
                        // KUN <--
                        // KMK -->
                        preRelease = release.preRelease,
                        draft = release.draft,
                        // KMK <--
                    )
                }
        }
    }
    // KMK <--

    // KUN -->
    private fun getMatchingAsset(release: GithubRelease, isFoss: Boolean): GitHubAsset? {
        val map = release.assets.associateBy { asset ->
            BUILD_TYPES.find { "-$it" in asset.name }
        }

        return if (!isFoss) {
            map[Build.SUPPORTED_ABIS[0]] ?: map[null]
        } else {
            map[FOSS]
        }
    }
    // KUN <--

    companion object {
        private const val FOSS = "foss"
        private val BUILD_TYPES = listOf(FOSS, "arm64-v8a", "armeabi-v7a", "x86_64", "x86")

        /**
         * Regular expression that matches a mention to a valid GitHub username, like it's
         * done in GitHub Flavored Markdown. It follows these constraints:
         *
         * - Alphanumeric with single hyphens (no consecutive hyphens)
         * - Cannot begin or end with a hyphen
         * - Max length of 39 characters
         *
         * Convert '(@cuong-tran)' to '([@cuong-tran](https://github.com/cuong-tran))'
         *
         * Reference: https://stackoverflow.com/a/30281147
         */
        private val gitHubUsernameMentionRegex = """\B@([a-z0-9](?:-(?=[a-z0-9])|[a-z0-9]){0,38}(?<=[a-z0-9]))"""
            .toRegex(RegexOption.IGNORE_CASE)

        // KMK -->
        private val getHubDownloadBadgeRegex = """\[!\[GitHub downloads]\(.*\)]\(.*\)"""
            .toRegex(RegexOption.IGNORE_CASE)

        /**
         * Convert from: https://github.com/komikku-app/komikku/compare/23d862d17...48fb4a2e6
         * to: [komikku-app/komikku@23d862d17...48fb4a2e6](https://github.com/komikku-app/komikku/compare/23d862d17...48fb4a2e6)
         */
        private val gitHubCommitsCompareRegex = """(\[[^]]+]\()?https://github\.com/(?<owner>[^/]+)/(?<repo>[^/]+)/compare/(?<from>[0-9a-f.rv]+)\.\.\.(?<to>[0-9a-f.rv]+)\)?"""
            .toRegex(RegexOption.IGNORE_CASE)
        // KMK <--
    }
}
