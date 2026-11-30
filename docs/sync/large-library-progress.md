# Large-library synchronization progress

This records the production-sync work against the real 20,362 manga / 384,372 chapter target. It is an implementation log, not a compatibility or performance guarantee.

The user's production library succeeds with chapter synchronization disabled and repeatedly fails with it enabled. Its actual upload exceeded the server's original 64 MiB decoded request limit. The synthetic 21.3 MB fixture below therefore understates production data and cannot establish an appropriate batch size. The approximately 60-second cancellation is still unassigned to a specific timeout or query.

## Active checklist

- [x] Fetch relevant upstream refs and audit the current client/server protocol.
- [x] Fix worker failure reporting, checkpoint order, concurrent worker entry, and duplicate response buffering.
- [x] Measure a target-count synthetic serialization baseline; record its limitations.
- [ ] Prove and fix disabled-section preservation for ordinary v2 manga-level changes before batching.
- [ ] Audit every SyncYomi HTTP timeout path and record phase-specific network timings.
- [ ] Measure true delta amplification and move safe change filtering into SQL queries.
- [ ] Reassess the daily full sync with explicit reconciliation tests.
- [ ] Profile official server queries, indexes, transactions, and render-cache work on an isolated large database.
- [ ] Expand fixtures beyond 64 MiB and 128 MiB with realistic custom fields.
- [ ] Benchmark and implement safe adaptive batches with durable per-account checkpoints.
- [ ] Run two-device, interruption, and large-library tests against official SyncYomi with chapters enabled.
- [ ] Recheck upstream, complete portability reports, and run final Gradle gates.

## Protocol and pipeline audit

- The client currently materializes the complete manga query and `backupMangas(...).toList()` before streaming the upload. `MangaBackupCreator` batches chapter, track, and history queries, but merged references and flat metadata still have per-manga lookups. The v2 response previously used `body.bytes()` plus whole-backup decoding; it now decodes one manga at a time, but still accumulates a complete `Backup` for the existing restore pipeline.
- Official SyncYomi v1.7.4 and `develop` accept partial v2 merge requests. The `X-Sync-Full` header controls the **response**, not whether omitted request manga are deleted. A first request at cursor zero receives a snapshot of the server's then-incomplete state. Applying that response as a completed full sync would invoke this client's absence-based manga, chapter, category, and history deletion paths on records not uploaded yet.
- Each changed merge renders and stores the server's whole backup cache inside a write transaction. Hundreds of small batches may therefore have quadratic total work. The server's default decoded request-body limit is 64 MiB; the reported installation config is 128 MiB. The full response is still potentially much larger than a batch.
- The official server's HTTP read/write budget is ten minutes. The reported roughly 60-second cancellations have not been reproduced or attributed to a specific client, proxy, or server deadline. Device/status bookkeeping has a separate five-second context and may log a secondary deadline when the store is busy. A first v2 request can also import pending v1 data before its merge.
- Stable v1.7.4's `/v2/deletions` acknowledges legacy chapter deletions; a unified `{items:[...]}` request can receive HTTP 200 with `acknowledged: 0`. The existing client retains unacknowledged tombstones. Development code has unified tombstone support, but a successful HTTP status alone is not a feature signal.
- The existing global cursor and last-pushed watermark were advanced before full-snapshot manga/history pruning on several success exits. Those updates now follow the local application. `resetHistory` now propagates a database failure, and the worker receives an explicit run outcome.
- The manga selection query already filters to manga with a newer manga or chapter timestamp. The later `changedSince` pass filters chapters inside those selected manga. A single chapter edit therefore does not imply converting all 384,372 chapters, though the selected parent still loads its chapter/history/tracking records and the 24-hour full run processes the entire library. Actual query counts and transfer amplification remain unmeasured.
- An ordinary v2 upload with a newer **manga-level** version can erase the server's category references, tracking, history, or custom overrides when those sections are disabled locally. Chapter-only edits do not bump manga version, so the server's version-first merge normally keeps its existing manga item; that does not protect manga-level edits. Force-push has a remote-copy safeguard, but ordinary v2 does not. No fix has been applied yet: blindly copying a snapshot could still race with a peer's concurrent edit.

## Changes in this batch

- Bound worker retries to three attempts for ordinary transient failures; retain WorkManager cancellation and fail immediately for a permanent server rejection or allocation failure.
- Prevent simultaneous scheduled/manual transfers with a process-wide run gate. Keep one-time automatic work separate from the periodic unique-work name and queue a force request behind active manual work.
- Decode v2 merge and force-push snapshot responses through `BackupReader`, retaining the current restore model and its wire format. A regression test checks manga content and root metadata against whole-message decoding.
- Add an opt-in synthetic serialization benchmark (`SYNC_BENCHMARK_SCENARIO` and optional `SYNC_BENCHMARK_DECODER`). It measures preparation, raw/gzip encoding, decode time, payload sizes, and JVM heap-pool peak. These numbers are local serialization measurements, not server or Android memory measurements.

### Serialization measurement on this Windows host

The deterministic target fixture has 20,362 manga, 384,372 chapters, 70,405 read-history records, and 17,429 tracking records. Both runs encoded 21,290,983 raw bytes / 2,354,131 gzip bytes. With the same test task and separate JVM runs, whole-message decode took 1,061 ms and peaked at 597,800,968 heap-pool bytes; entry-by-entry decode took 1,070 ms and peaked at 582,690,968 bytes. The observed peak reduction was about 15.1 MB (2.5%). This includes fixture construction and both encoders, so it is **not** the standalone decoder's allocation or an Android-device measurement. Real custom metadata and server responses can differ substantially.

## Remaining work and validation boundary

- Durable per-account batch sessions, adaptive batch sizing, a safe final snapshot/reconciliation step, bounded database enumeration, and streaming restoration are **not implemented** yet. The current client still sends one merge request. Do not treat this checkpoint batch as the requested production-grade large-library solution.
- A batch implementation needs the full category set on every manga request, a separate session cursor, no absence heuristics on interim responses, and a final complete snapshot after every upload succeeds. Global cursor and watermark changes belong after local restore. Ambiguous accepted-but-response-lost requests need replay tests.
- Benchmark server render-cache growth, SQLite lock time, low-memory response handling, and two-device conflict/deletion behavior against a pinned official v1.7.4 container before selecting batch limits. Docker, Podman, Go, and WSL are unavailable on this local machine, so no local official-server integration run has been performed.
- Anikku's integration tests are opt-in against a manually started server, with externally supplied API keys; its CI does not provision a container. Suwayomi's synchronization is per-user and will need its own persistent session store. No cross-repository implementation was ported in this batch.
- A new opt-in official v1.7.4 wire-test harness and disposable-container runner are present, but Docker is unavailable here; the server behavior assertions remain unexecuted.
