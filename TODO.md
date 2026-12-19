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

- [ ] 信頼された接続設定に限って既定の180秒・10000行・64 MiBを引き下げられる設定案を実装する。検索リクエストから上限を緩められないようにし、実際の上限を status に記録する。最大行数+1 の JDBC maxRows と適切な fetchSize の採用可否を H2 で検証する。これらがDB内部処理量を保証しないことを説明する。
- [ ] 接続・metadata・fetch の待ち時間とキャンセルの境界を整理する。ドライバー非対応時の扱いを定義し、サーバー停止を断定しない。Oracle の Resource Manager と実行計画による制御は実機待ちとする。
- [ ] 巨大文字列の Reader による上限付き取得、行バッファのメモリ使用量、書き込み途中の障害時の扱いを検討・実装する。部分行が残った場合は resultComplete=false とし、利用側が判別できる仕様にする。status の途中書き込み対策も検討する。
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
