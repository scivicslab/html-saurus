
## アクターをやめる提案をしない（2026-09-01）

html-saurusのPDF取り込みを共通ライブラリへ載せ替えるとき、`JobRegistry`が`ExecutorService`を受け取って生のスレッドで仕事を走らせる設計にし、`PdfImportJobActor`を消した。「進捗のフィールドが`volatile`なら1つの書き手と複数の読み手には足りる」という理由を付けた。

指摘：アクターをやめるのは常に悪い判断である。

**なぜ悪いか（この件に固有の点）**：共通ライブラリが受け取るものは、載せ替えた全アプリに配られる。`ExecutorService`を受け取る形にすると、4つのアプリすべてがアクターの外へ出る。共通化は良い形を1つに集める作業であって、悪い形を配る作業ではない。

**直した形**：`JobRegistry`は`ActorSystem`を受け取り、ジョブ1件につき子アクターを1個作って、仕事をそのアクターへ`tell`する。`Job`がそのアクターのPOJOになる。

**次から**：POJO-actorに関わる変更に入る前に、記録済みの教訓（`feedback_use_pojo_actor`）を先に読む。既存コードがアクターを使っているとき、それを外す変更は理由の如何によらず提案しない。

## プログラムの制約を、そのプログラムを読まずに断定しない（2026-09-02）

E2Eプログラムの結果を報告するとき、`DocIdResolutionE2E`について「接続先28005がプログラムに直書きされており、上書きする引数も環境変数もない。実行不能」と書いた。実際にはその38行目が`System.getenv().getOrDefault("PORTAL_URL", ...)`であり、環境変数で上書きできた。`PORTAL_URL=http://localhost:28001`を与えたら走り、11件成功・5件失敗という結果が出た。走らせられないという報告のせいで、その5件は誰にも見えていなかった。

同じ日に同じ形の誤りをもう1つ犯している。5つの`*E2E`が`mvn test`で走らないことを「テストの穴」と報告した。テスト標準（`TestingStandard_260404_oo01`）を読めば、E2Eは`main()`で書きMavenライフサイクルに載せないと定めてある。5つは標準どおりに書かれていた。

**共通する形**：あるものが「できない」と報告する前に、その根拠になる実体（ソース、標準文書）を読んでいない。できるという報告は実行して確かめるのに、できないという報告は確かめずに出していた。否定的な結論のほうが検証されないまま通る。

**次から**：

- 「〜できない」「〜が無い」「実行不能」と書く前に、その判断の根拠になるファイルを開いて該当行を引く。引けないなら、その文を書かない。
- テストプログラムの起動方法を語るときは、`main`の先頭と定数宣言（環境変数・引数の読み取り）を読む。クラスのJavadocにも使い方が書いてある。
- 「プログラム」のように、テスト側と製品側のどちらとも取れる語で対象を指さない。`限定修飾子＋名称＋種別`で、どのリポジトリのどのファイルかまで言う（`023_NamingByTypeAndInstance_260628_oo01`）。

## Bulk operations: apply the single-item operation to each item
- Correction (2026-10-17): for "PDF (bulk directory)" I first submitted one Batch Job per PDF, then
  warned of memory and rebuild costs, then over-corrected into one sequential job. The user wanted
  plain "submit each file as a job" — the single-item path applied per file.
- Rule: when asked for a bulk version of an existing operation, loop the existing single-item path.
  Do not redesign the job model; do not volunteer cost warnings as a reason to deviate.

## 一部の変更だけをコミットするときは、コミットされる木をビルドしてから push する

- 事象: 別の作業の未コミットの変更と同じファイル（`PortalServer.java`）に自分の変更が混ざっていたので、`git diff -U0` から自分のハンクだけを選んで `git apply --cached --unidiff-zero` で index に載せた。コンテキストの無い挿入ハンクは、行番号だけで位置が決まり、`/api/related` のブロックの内側と、Javadoc の途中に入った。作業ツリーではコンパイルもテストも通っていたので、気づかずに push した。リリース用のクリーンな clone でビルドして、初めてコンパイルエラーと 2 件のテスト失敗で分かった。
- ルール: 一部の変更だけをコミットするときは、(1) 位置の曖昧なハンク選択を避け、HEAD の内容に自分の編集を当て直した内容を `git hash-object -w` と `git update-index --cacheinfo` で index に載せる、(2) push の前に、コミットされる木そのもの（クリーンな clone か `git stash --keep-index`）でビルドとテストを通す。作業ツリーで通ることは、コミットされる木で通ることを保証しない。


## 「全部 POJO-actor に」と言われたら、待つ・数える・順番を持つ・時間を測る、の 4 種を全部探す

- 事象: 自前の非同期は Thread や ExecutorService だけではない。`synchronized` の取得待ち、ticket と `get()` で作った順番待ち、`volatile` の旗、`AtomicLong` の名前の連番、1 秒ごとの `get(1s)` の見張り、`setExecutor(null)`（受け付けスレッドで逐次処理）も、同じ「自前の並行制御」だった。
- ルール: 棚卸しは構文の一覧（thread / executor / latch / lock / volatile / sleep / `supplyAsync`）を機械的に走査し、さらに「待つ」「順番を持つ」「状態を守る」「時間を測る」の 4 つの役割で読み直す。置き換えの形は、状態を守るなら 1 つの POJO を actor にして mailbox を使い、順番なら key ごとの actor にし、待ちなら `ask().join()` かその場の `allOf().join()` にする。


## 試験の合図に子プロセスを使わない（2026-12）

- 事象: 一回きりの合図（Hold）を `sleep` の子プロセスと `onExit()` で作った。chat-01 から「子プロセスは合図の道具ではなく、本物に似た偽物になる」と是正された。
- ルール: 待ちの合図は、アクターのメッセージで完了する future（アクターの状態として持ち、`tell(f -> f.complete(null))` で開ける）にする。時間の待ちは、Scheduler が自分宛てに送るメッセージ（`Ticks`、`Waits`）。待つ側が `get()` する。

## コールバックから future への橋は、コールバックを持つライブラリに置く（2026-12）

- 事象: 利用側の `BrokerCalls` に橋を残して「blocked」とした。橋の置き場所が違った。
- ルール: 自前のライブラリ（gpu-broker-client）が callback API しか持たないなら、ライブラリ側に継続形（future を返す API）を足す。既存 API は残し、版番号は人が決める。
