# miku-rdb-select-java 開発引き継ぎ

担当候補は Luna または Terra です。CLI の初期実装と Maven ビルド、H2 テストを作成しました。Oracle 実機は未検証です。Java/JDBC 版が製品本体です。Oracle を優先し、[Agent Skills 版](https://github.com/igapyon/miku-rdb-select-skills) からも利用できるようにします。生成AIが少数の結果を得るためにDBへ過大な負荷をかけることを特に懸念しています。

## 採用済みの入出力

初版は次の入出力で進めます。README に実装済みの呼び出し方を記載します。

- 検索1回につき入力JSONは1個、SQLは1文。SQLと型付きのバインド値を同じJSONに格納します。接続情報はローカル設定で管理し、認証情報を入力やログに含めません。
- 既定の保存先は作業対象のリポジトリルートからの相対パスです。呼び出し元が作業対象のルートを解決済みなら、そのルートを優先します。Gitの除外対象であることを保存前に確認します。
- CLIが日付ごとに5桁の番号を00001から排他的に確保します。再実行も新規採番し、既存ファイルを上書きしません。日付はディレクトリとファイル名で統一し、テーブル名を含めません。
- 入力名から末尾の `.json` を除き、各出力の接尾辞を付けます。検索結果は1レコード1行。実行状態やログを混ぜません。計画は取得できた場合のみ出力します。

```text
workplace/20261219/miku-rdb-query/
  miku-rdb-query-20261219-00001.json
  miku-rdb-query-20261219-00001-rows.jsonl
  miku-rdb-query-20261219-00001-status.json
  miku-rdb-query-20261219-00001-metadata.json
  miku-rdb-query-20261219-00001-plan.json
```

入力例（キー名は案）

```json
{"sql":"SELECT order_id FROM orders WHERE customer_id = ? ORDER BY order_id FETCH FIRST 10 ROWS ONLY","parameters":[{"type":"INTEGER","value":42}]}
```

## 1. 最初に CLI とスキルの境界を決める

- [ ] Java とビルド環境、配布方法、ドライバーの指定方法を決め、最小のビルドとテストを用意する。参考は `miku-javaclass2json-java`。
- [ ] 入力を受け取って採番し、実際の保存パスを機械可読形式で返す手順を決める。案として標準入力からJSONを受け、CLIが採番した原本を保存する。再実行時の原本も保持する。
- [ ] 接続設定ファイル、作業ルート指定、日付のタイムゾーン、番号枯渇時の動作、終了コード、状態JSONの項目を確定する。並行起動でも入力・出力の一部が残る番号を再利用しない。
- [ ] バインドの型・順序・NULL、数値精度、日時、重複列名、巨大な値やLOBの扱いを定義する。README とヘルプに実際の仕様を反映し、スキル側と例を共有する。

## 2. 最初の検索を通す

- [ ] ローカルの読み取り専用テスト用DBで、入力検査、型付きバインド、検索、JSONL、状態JSONまで通す。
- [ ] 初版では SQL の構文検査は行わず、単一 SELECT を入力規約として DB に委ねる。値は PreparedStatement にバインドし executeQuery() で実行する。将来バージョンでは方言を考慮した構文検査を検討する。
- [ ] 専用DBユーザーの参照権限と関数実行権限の設定をREADMEで利用者に依頼する。SELECT検査やJDBCの読み取り専用指定だけでは副作用を防げない。CLI独自のテーブル許可リストは将来案。
- [ ] 既定値はSQL実行180秒、最大10,000件、最大64 MiB。結果を順次書き、UTF-8のバイト数と件数をCLIでも制限する。行の途中で切らず、上限ちょうどの全件取得と超過を区別する。
- [ ] タイムアウト、件数超過、サイズ超過、SQLエラー、正常終了を区別し、出力済み件数と完全性を返す。キャンセル要求だけでDB側の停止を断定しない。CLIプロセスごとに同時1件とする案と、利用者設定をAIが緩められない仕組みを検討する。

## 3. Oracle と他のDB

- [ ] 非OracleではOracle固有のSQLを送らず、共通の入力検査と制限で検索する。未対応、無効、権限不足、取得失敗を区別する。
- [ ] Oracle の任意機能として EXPLAIN PLAN と PLAN_TABLE を検証する。計画表の権限、読み取り専用環境、バインドによる推定差を確認する。コストによる自動拒否は実測後に判断する。
- [ ] Resource Manager は設定済みのDBでJDBCセッションから利用できる場合のみ検討する。管理者設定をCLIで変更しない。論理I/O超過でSQLが中断された場合の状態を確認する。
- [ ] tables、describe、capabilities、explain の独立コマンドは候補。利用可能な機能の判定方法をスキル側へ伝える。

## 初期実装の残り

- [ ] 設定可能な上限と、呼び出し元が上限を緩められない仕組みを決める。現在は 180 秒、10,000 件、64 MiB の固定値です。
- [ ] 書き込み途中の障害と巨大な列値を検証し、部分行とメモリ使用量の扱いを明確にする。現在の JDBC 取得はドライバーが巨大な値をメモリに載せる場合があります。
- [ ] 同時実行時の採番競合、過去の欠番、出力だけが残る番号を含む再利用防止を検証する。
- [ ] 接続エラー、設定エラー、JDBC 非対応とタイムアウトの診断を整備し、機密を出さずに原因を確認できるようにする。
- [ ] 配布時の依存ライブラリーのライセンス表示を整える。shade は重複リソース警告を出します。

## 完了確認

- [ ] 同じ日の並行実行、再実行、日付変更、既存ファイル、Git除外漏れ、異常終了をテストする。
- [ ] 0件、上限ちょうど、1件超過、マルチバイト文字、途中タイムアウト、バインド不一致を検証する。初版では禁止 SQL の事前検査は行わない。
- [ ] Oracle と非Oracleで確認した製品・ドライバー・テスト手順を記録する。実機未確認の項目は未検証と明記する。実データや認証情報はコミットしない。

## Luna 実装計画（0.4.1 ベース、2026-12-19）

担当: Luna。Oracle 実機接続は現在利用できないため、H2 と JDBC テストダブルで検証できる改善を先行する。以下の順に独立した変更単位で進め、各段階で `mvn --batch-mode --no-transfer-progress verify` を実行する。失敗は原因を修正してから次へ進む。

共通条件: Java 8 bytecode、既存の CLI 引数・終了コード・ファイル名・JSONL・列ごと1行のメタデータ・status/connection の整形 JSON を維持する。既存 JSON キーの意味を変える場合は schemaVersion と利用側の互換性を検討する。README と --help を実装に合わせて更新する。実データ、認証情報、例外の生メッセージは記録しない。

### L1 診断の改善（高）

- [x] Main.run の処理段階を status に記録し、固定 diagnosticCode と SQLException の SQLState/vendorCode を出力する。予約前の失敗は従来どおり固定 stderr 診断で識別する。予約直後に status の schemaVersion/queryId を設定する。
- [ ] H2 の存在しないテーブル、接続失敗、型不一致と SQLTimeoutException で終了コード、resultComplete、診断項目を検証する。SQL・URL・パスワードが例外メッセージ経由で漏れないことをテストする。現在は重複列と未対応型、および診断コードの確認を追加済み。

### L2 メタデータの正確性と効率（高）

- [x] DatabaseMetaData.getColumns の取得結果を同一実行内で元テーブル単位に再利用する。catalog/schema/table の照合は厳密に行い、schemaPattern を含むパターン引数の特殊文字をエスケープする。由来が特定できない列は推測しない。
- [ ] ResultSetMetaData の任意 getter が SQLFeatureNotSupportedException を返しても基本検索を継続できるようにする。database metadata の一部取得不能と照合不能を区別し、取得できた項目を維持する。NULL の数値項目を 0 と混同しない。
- [ ] H2 の複数列、別名、式、コメント、デフォルト値、特殊文字を含む識別子と、JDBC テストダブルの呼び出し回数・未対応項目で検証する。Oracle 固有の取得可否は未検証として記録する。

### L3 結果の型・入力検証（高）

- [x] 行取得前に JDBC 型を検査し、0件でも未対応型と Oracle のタイムゾーン型を拒否する。Oracle DATE の時刻保持と DECIMAL の文字列表現は既存どおり維持する。
- [ ] JSON の重複キー、末尾の余分な JSON、型不正、存在しない日付を拒否する。バインド値を接続前に検証できる範囲で検証する。既存の正当な入力は維持する。
- [ ] H2 の0件と未対応型、既存の数値・日時・NULL、異常入力で回帰を確認する。

### L4 DB 負荷とメモリ・出力制限（高）

- [x] JDBC query は forward-only / read-only の ResultSet を使い、fetch size 100 行を要求する。行数または JSONL バイト上限到達時は Statement.cancel() を要求して ResultSet を閉じる。fetch size とキャンセルはドライバー依存の best-effort で、DBサーバー側の停止保証ではない。
- [x] JDBC transaction isolation を `TRANSACTION_READ_COMMITTED` に明示し、auto-commit を無効にする。結果処理後は正常・上限・エラーを問わず rollback し、commit は行わない。
- [ ] H2 / Oracle JDBC で READ_COMMITTED の設定と、成功・上限・SQL error 時の transaction rollback、未対応 driver の診断を確認する。
- [x] JDBC 実行前に `status: running` を作成し、phase checkpoint と100行ごとに一時ファイルから置換する（atomic move 対応時は原子的）。最終 status は JDBC resource の close 完了後に更新するため、close/cancel 中の停止も `running` と最終 checkpoint で判別できる。
- [ ] JDBC resource の close/cancel 中断、強制終了、status 更新失敗の診断を再現して確認する。
- [ ] H2 / Oracle JDBC で fetch size、上限到達時の追加 fetch と cancel の挙動を確認する。巨大な単一値が上限判定前にメモリへ載る制約も別途扱う。
- [ ] 信頼された接続設定に限って既定の180秒・10000行・64 MiBを引き下げられる設定案を実装する。検索リクエストから上限を緩められないようにし、実際の上限を status に記録する。最大行数+1 の JDBC maxRows の採用可否を H2 で検証する。これらがDB内部処理量を保証しないことを説明する。
- [ ] 接続・metadata・fetch の待ち時間とキャンセルの境界を整理する。ドライバー非対応時の扱いを定義し、サーバー停止を断定しない。Oracle の Resource Manager と実行計画による制御は実機待ちとする。
- [ ] 巨大文字列の Reader による上限付き取得、行バッファのメモリ使用量、書き込み途中の障害時の扱いを検討・実装する。部分行が残った場合は resultComplete=false とし、利用側が判別できる仕様にする。
- [ ] 小さな設定上限を使い、上限ちょうど、1件超過、UTF-8 多バイト、巨大値、タイムアウト、I/O 障害を再現する。

### L5 保守性・配布・ドキュメント（中）

- [ ] Main.java の入力検証、出力管理、JDBC 実行、列情報、型変換の責務を必要な範囲で分割する。公開 CLI の挙動を維持し、機能変更と分けてレビューできるようにする。
- [ ] shaded JAR の依存ライブラリーの LICENSE/NOTICE を確認し、必要な表示を整備する。バージョン表示と JAR 名の整合性を確認する。
- [ ] 既存 TODO の実装済み項目を実装・テスト根拠に基づき整理する。README/--help に両メタデータの完全な JSON 例と sourceStatus の値、診断仕様、制限事項を反映する。スキル版への契約変更の引き継ぎ事項を記録する。

### 完了条件

- [ ] 全段階の実装とテスト、Maven verify が成功し、生成 JAR の --version と --help を確認できること。
- [ ] 現行の14テストを維持し、追加テストで各改善の正常系・異常系を確認すること。
- [ ] 各段階の差分、検証結果、残課題を TODO に記録すること。バージョン更新・公開は別途指示に従う。

### L6 README と --help の契約整備（優先、0.4.2 ベース）

担当: Luna。L4/L5 の大規模変更を待たず、以下の順で対応する。実装の根拠は Main.java、MainTest.java と実際の CLI 出力とする。Oracle 実機は不要。

- [x] 診断の `phase=status` 上書きを削除し、予約後・connection ファイル保存前に schemaVersion/queryId/phase を初期化した。成功と行数上限は `complete`、重複ラベルは `metadata`、接続失敗は `connect` となることを MainTest で確認した。接続失敗では終了コード5、JDBC_ERROR、resultComplete=false、stderrへのURL非出力も確認した。
- [x] README と --help に status 項目、phase、diagnosticCode、MKR01/MKR02/MKR03、JDBC SQLState/vendorCode、予約前失敗、部分出力、終了コード、resultComplete を記載した。
- [x] README に標準出力、rows、metadata、database metadata、connection、成功 status、重複ラベル失敗 status の一貫した例を掲載し、help にも status と両メタデータの列行例を記載した。README の全JSON/JSONL例をパーサーで確認し、JSONL例のUTF-8バイト数68を確認した。完全な出力例はREADMEを参照する構成。
- [x] ResultSetMetaData と DatabaseMetaData の schemaVersion、全出力キー、キャメルケース名、列ごと1行、sourceStatus と未照合時の項目を README/help に反映した。ドライバー差がある項目は例示値と明記した。
- [x] 入力必須項目、許容型、型付きnull、1 MiB上限、metadata.database、設定必須/任意項目、パス解決をREADME/helpに記載した。厳密な日付検証を保証する説明は加えていない。
- [x] Asia/Tokyo の採番、Git除外条件、ファイル名、0件時の未対応型拒否、JSONL型、タイムアウト・行数・バイト制限をREADME/helpに反映した。
- [x] `mvn --batch-mode --no-transfer-progress clean verify` 成功（16 tests）。H2統合テストで通常取得、database metadata、0件、重複列SQLエラー、未対応型診断、接続失敗を確認。READMEの7 JSON例と2行JSONL例をパースし、JSONL例のUTF-8バイト数68も確認した。生成JARの `--version` は0.4.2、`--help` の更新項目を確認し、`git diff --check` 成功。

完了条件: README と --help の契約整備は完了。完全な出力例はREADMEに集約し、helpから参照する。接続失敗phaseの専用テスト、Maven clean verify、生成JARのversion/help確認が完了した。既存の CLI 引数、終了コード、ファイル名、メタデータ項目名、整形方式は維持した。Oracle 実機未検証の記載を維持する。バージョン更新と公開は別途指示に従う。

### Oracle 実機待ち

Oracle DATE/TIMESTAMP/NUMBER の実際の取得値、別名・物理列の対応、REMARKS/COLUMN_DEF、権限不足時の挙動、接続・検索・フェッチのタイムアウト、EXPLAIN PLAN、Resource Manager を実機検証項目として残す。H2 やプロキシの成功を Oracle 実機の成功として扱わない。

## Luna 実装計画（0.4.3 自己レビュー後、2026-12-20）

担当: Luna。既存計画の L4/L5 に関連する次回の具体的な実装指示です。以下の R1〜R6 を順に進めます（既存の L 番号との重複を避けるため R 番号を使用）。Java 8 互換性、CLI 引数、出力ファイル名、JSON 契約、READ_COMMITTED、autoCommit=false、forward-only/read-only、fetch size 100、query timeout 180 秒、上限時 cancel、rollback を維持する。各段階で既存テストを実行し、結果をここに記録する。

### R1 異常終了時の状態管理（最優先）

- [x] `QueryExecutor.Result` を呼び出し側でも実行途中から参照できる状態管理に変更した。JSONL 行の書き込み成功ごとに件数・バイト数を更新し、例外時も Main が進捗を保持する。
- [x] rollback 前 checkpoint は `running` と `resultComplete=false` を保存する。最終 status は QueryExecutor の rollback と JdbcSession の Connection・クラスローダー解放後に Main が保存する。
- [x] metadata 出力の成功フラグを Result に保持し、後続処理失敗時も生成成功したファイルのパスを返す。
- [ ] JDBC fetch の途中例外、rollback 失敗、metadata 書き込み失敗をテストダブル等で再現する。出力済み件数の保持、resultComplete=false、生成成功したファイルのみのパス返却を確認する。

### R2 出力ファイル管理の分離

- [x] 日付ディレクトリ生成、連番採番、予約、Git ignore・未追跡確認、出力パス管理を `QueryFiles` へ移した。
- [ ] `QueryFiles` インスタンスで予約済み queryId とパスを保持し、オプションの出力も管理する。既存の CREATE_NEW による排他予約と残存ファイルの衝突回避を保持する。
- [ ] 採番ごとの Git プロセス起動回数を削減する。候補パスごとの ignore・未追跡検査の意味を維持する。
- [ ] 並行予約、欠番、metadata のみ残る番号、Git 除外漏れを既存・追加テストで確認する。

### R3 JSONL 出力処理の整理

- [x] `Main.LimitedBuffer` を削除し、テストを実運用の `JsonlWriter` に移した。
- [x] JSONL 行数・UTF-8 バイト数を `JsonlWriter` が更新し、QueryExecutor は writer の件数を実行結果へ反映する。
- [ ] 最大10,000行・64 MiB（改行込み）、上限ちょうどと超過の区別、行単位の制限を維持する。行数上限の追加 next() と cancel の現行契約を維持する。
- [ ] 小さなバイト上限で UTF-8 多バイト文字、ちょうどの上限、超過する行の非出力を確認する。

### R4 クラス間依存の整理

- [x] 共通 JSON mapper と未知フィールド検証を `JsonSupport` に移し、metadata JSON 整形を `ResultMetadata` に移した。
- [ ] 診断コード、終了コード、status 初期化・checkpoint・終端更新を `QueryStatus` に集約する。
- [ ] テストが専用クラスを直接参照するよう変更し、`Main` のテスト用委譲メソッド・未使用 import・未使用メソッドを削除する。
- [ ] 残る `Main` への逆依存とテスト用委譲メソッドを除去する。JDBC 定数・制限は対応する責務のクラスに置く。Main は CLI 入口と実行の orchestration を担当する。

### R5 入力検証とタイムアウト

- [x] request/config の不正 JSON 構文を `rejected`、終了コード2、INVALID_REQUEST に分類する。ファイル I/O 障害は終了コード6のまま。
- [x] timeout は PreparedStatement.setQueryTimeout による query execution の制御であり、connection・metadata・cancel・rollback・close のポータブルな期限はないことをREADMEに明記した。ドライバー依存の停止は保証しない。
- [x] README に不正 JSON を rejected とする入力契約を反映した。既存 help の診断・timeout説明は該当契約に合致する。

### R6 回帰テストと完了条件

- [ ] 正常終了、0件、行数・バイト上限、途中 SQLException、timeout、rollback 失敗、status の状態遷移、metadata 書き込み失敗、不正 JSON、並行ファイル予約を確認する。
- [ ] 既存16件のテストと追加回帰テストを維持し、`mvn clean verify` を成功させる。生成 JAR の `--help` と `--version` を確認し、`git diff --check` を実行する。
- [ ] 実装・検証の結果と残課題を TODO に記録する。Oracle 実機検証、バージョン更新、公開は既存計画に従う。

### 自己レビュー後の残作業と優先順位（2026-12-20）

自己レビュー時点の評価は 82/100。commit `bc62b34` と README/TODO の更新内容を静的に確認した。直近の Maven test は既存16件が成功している。以下を既存 R1〜R6 の補足とし、異常系の品質改善を優先する。

- [ ] **高・入力検証（R5）** `JsonSupport` の mapper で request/config の重複キーと末尾の余分な JSON を拒否する。正常な単一 JSON、空白のみの末尾、不正な構文、重複キー、連続する JSON をテストする。入力拒否は終了コード2、ファイル I/O 障害は6を確認する。
- [ ] **高・異常系回帰テスト（R1/R6）** JDBC テストダブルで fetch 途中、rollback、ResultSet/Statement/Connection の close、metadata 書き込みの失敗と SQLTimeoutException を再現する。出力済み行数・UTF-8 バイト数、診断コード、resultComplete=false、成功済み metadata のパス返却を確認する。解放処理中の status は running で resultComplete=false となることを確認する。
- [ ] **高・停止対策（R5）** 既存の query timeout 180秒を維持し、接続・metadata・fetch・cancel・rollback・close で長時間停止するケースの対策を設計する。ドライバーのタイムアウト機能とプロセス単位の期限の適用範囲を検討し、H2 とテストダブルで検証可能な範囲を実装する。DBサーバー側の停止は断定しない。Oracle 固有の挙動は実機検証に残す。README への制約記載は実施済みだが、停止対策の実装は未完了。
- [ ] **中・状態管理の集約（R4）** `QueryStatus` に初期化、checkpoint、診断、終端状態、終了コードを集約する。`QueryExecutor` の終端結果は JDBCSession の解放完了後に確定し、実行中の status と最終 status の契約をテストする。
- [ ] **中・採番効率（R2）** `QueryFiles` に stdout パス一覧生成を移し、Git の検査を候補パス単位で維持しながらプロセス起動回数を減らす。既存番号、残存 output、並行予約、Git 除外漏れのテストを維持する。
- [ ] **低・コード整理（R3/R4）** `Main` の不要な委譲メソッドと import を削除し、テストは専用クラスを直接参照する。JSONL の行数・バイト数の二重管理を解消し、多バイト文字を含む上限ちょうどと超過を実 writer で確認する。
- [ ] **最終確認（R6）** README と CLI help の説明を実装に揃え、`mvn clean verify`、生成 JAR の `--help` と `--version`、`git diff --check` を実施し、実際のテスト件数と残課題を記録する。

## Luna 実装計画（0.4.6 タイムアウト自己レビュー後）

担当: Luna。対象は commit `ad3f45ae` のタイムアウト実装です。今回の対応は以下の3項目に限定します。

- [ ] 上限検証: `queryTimeoutSeconds` の正の値は最大 1,073,741 秒（`Integer.MAX_VALUE / 2000`）とする。Oracle Thin の読み取りタイムアウトをミリ秒に換算しても符号付き32-bit整数に収まるよう、全ドライバ共通の設定検証で上限超過を入力エラー（終了コード2）とする。未指定180秒、0以下30秒補正、正の範囲内の値、2倍および3倍＋10秒の計算は維持する。上限ちょうど、上限＋1、整数最大値、既存の境界値をテストする。Oracle JDBC の import や依存追加は不要。
- [ ] CLI help: 接続設定の任意項目一覧と Oracle JSON サンプルに `queryTimeoutSeconds` を追加する。秒単位、既定180秒、0以下30秒補正、最大値、範囲外の拒否、Oracle Thin の2倍、プロセス期限の3倍＋10秒を README と help で整合させる。
- [ ] 実効タイムアウトの出力: `-connection.json` をすべての有効な接続設定で生成し、既存の任意の id/displayName/description に加え、補正後の `queryTimeoutSeconds`、Oracle Thin の `oracleReadTimeoutSeconds`（2倍、その他のドライバは JSON null）、`processTimeoutSeconds`（3倍＋10秒）を秒単位で保存する。既定の Oracle Thin は180/360/550、0以下を補正した場合は30/60/100、Oracle Thin 以外の既定値は180/null/550となる。実際に設定する値と出力値は同じ計算結果を使用する。接続情報の任意メタデータがなくてもファイルを予約し、既存の stdout `connection` パスで返す。URL・ユーザー名・認証情報は含めない。README/help の出力契約・例と既存テストを更新し、既定値・補正値・正の指定値・非Oracle・任意メタデータなしのケースを検証する。
- [ ] 完了確認: `mvn clean verify`、生成 JAR の `--help` と `--version`、`git diff --check` を実施し、結果を記録する。

### 後日対応（今回はスキップ）

- [ ] 実際の CLI 入口から接続 JSON の読み込み、指定値に基づく期限更新、停止した処理の強制終了コード7までを別 JVM で確認する結合テスト。既存の短時間 watchdog テストは維持する。Oracle 実機検証は別途残す。
