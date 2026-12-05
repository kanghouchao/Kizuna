# 行ロックは外部キーの連鎖の向きに押さえる

Status: Accepted

## 決定時の背景

#732（予実交差の守衛）の実装で、レビューの指摘が 4 巡続いた。1 巡目は元実装の check-then-act の欠陥
だったが、2〜4 巡目はいずれも 1 巡目の修正が持ち込んだロック順序の環である。同じ盲点が 3 回に分かれて
現れた形で、盲点そのものはひとつに尽きる。

> **どの書き込みが、どの親行のロックを暗黙に要求するか**が順序の検討に入っていなかった。

明示的に押さえる行だけを数えて「1 行しか押さえないから環にならない」と判断したが、
INSERT や外部キー列を変える UPDATE は、外部キー検査を通じて親行のロックを要求する。#740 はその都度
1 件ずつ潰して収束させたが、順序の規則そのものは書かれないままだった。

### PostgreSQL 側の事実（PostgreSQL 18.4 で実測）

順序を論じるには、どの操作がどの強さのロックを載せるかが要る。以下は本リポジトリの開発環境と同じ
`postgres:18-alpine` に対して実際に走らせて確かめた。

1. 行ロックは 4 段（KEY SHARE < SHARE < NO KEY UPDATE < UPDATE）。**FOR KEY SHARE が衝突する相手は
   FOR UPDATE だけ**である。
2. 子表への INSERT と、外部キー列の値を変える UPDATE は、参照先の親行に **FOR KEY SHARE** を要求する。
   DELETE は自分の行を **FOR UPDATE** で押さえる。
3. UPDATE が自分の行に載せる強さは、変えた列が「キー列」かどうかで決まる。**キー列とは、部分でも式でも
   ない一意索引の列**（＝外部キーの参照先になれる索引の列）である。実測した 6 例：

   | 変える列 | 載る強さ |
   | --- | --- |
   | 主キー列 | FOR UPDATE |
   | 部分でない一意索引のキー列 | FOR UPDATE |
   | **部分**一意索引のキー列（`t_attendances.business_date` など） | FOR NO KEY UPDATE |
   | 部分索引の述語にだけ出る列（`t_attendances.cancelled_at`） | FOR NO KEY UPDATE |
   | 一意でない索引の列 | FOR NO KEY UPDATE |
   | どの索引にも出ない列 | FOR NO KEY UPDATE |

4. 外部キー検査の走る順序は、INSERT 側（親行への key share）も DELETE 側（検査と連鎖）も **制約の作成順**
   である（名前順ではない）。同名の 2 制約を作成順だけ入れ替えると、違反として鳴る制約が入れ替わることを
   両方向で確認した。本リポジトリの作成順は `db.changelog-master.yaml` の include 順＝ファイル番号順で決まる。
5. 明示的な `@Lock(PESSIMISTIC_WRITE)` の読み口が PostgreSQL へ送るのは `FOR UPDATE` ではなく
   **`FOR NO KEY UPDATE`** である（待っている文を `pg_stat_activity` で読むと `... for no key update of o1_0` と
   出る）。握られた行は別の取引の FOR KEY SHARE を通し、FOR SHARE と FOR NO KEY UPDATE を弾く。素の `FOR UPDATE` で握った行は
   FOR KEY SHARE も弾く（`RoleRowLockPremiseIntegrationTest` が両方を固定する）。逆向きも同じで、別の取引が
   FOR KEY SHARE を握る行でも明示ロックの読み口は待たず、待つのは native の `for update` だけである
   （`MemberRowLockStrengthIntegrationTest`）。行に FOR UPDATE を載せる読み口は、native で `for update` と
   書いたものだけである。

事実 3 と 5 から効く帰結がある。本 ADR が扱う 5 表で**主キーを書き換える経路は無い**ので、これらの表の行に
FOR UPDATE を載せるのは DELETE だけである（UPDATE 文も明示ロックの読み口も FOR NO KEY UPDATE で済む）。

そこから、**待ちの結節点になれる行は 3 通り**に絞れる — DELETE が押さえた行、明示ロックの読み口が押さえた
行、そして UPDATE された行である。後の 2 つは同じ強さ（FOR NO KEY UPDATE）で、互いと DELETE を待たせるが、
key share は待たせない。**5 表で key share を待たせるのは DELETE が押さえた行だけ**である（隣接表では、店舗の略称の
ようなキー列の UPDATE も同じ強さを載せる）。逆に、外部キー検査が
要求する key share どうしは衝突せず、key share と FOR NO KEY UPDATE も衝突しないので、**書き込みが親行へ
要求するだけの key share は、ほかの key share も FOR NO KEY UPDATE も待たせない**。待たせる相手は親行の DELETE
だけで、この衝突はどちらが先に取っても起こる — 先に置かれた key share は、後から来る DELETE を挿入側の取引が
終わるまで待たせる。洗うべき対はこの 3 通りに対応する 3 群で尽きる。

## 決定

**行ロックは外部キーの連鎖の向き（上流 → 下流）に押さえる。**

```
t_stores ─┬─ t_cast_enrollments ─┬─ t_shifts ─┬─ t_shift_requests
          │                      │            └─ t_attendances ── t_attendance_corrections
          │                      └─ t_cast_profiles / 在籍履歴二表 / t_cast_invitations
          └─ （t_user_stores ほかの店舗スコープ表）
```

この向きを選ぶ理由は二つある。

- **削除の連鎖は必ず上流から下流へ進む。** 逆向きは選べない。店舗削除はキャストへ、キャストの削除は
  シフトへ連鎖する（いずれも CASCADE）。
- **INSERT が要求する親行の key share もこの向きに並ぶ。** 5 表とも外部キーの宣言順が
  store → cast → shift で揃っているため（前節の事実 4）、書き込み側は放っておけばこの順で進む。

**`t_users` はこの向きの、明示された例外である。** 監査列（`created_by` / `updated_by` / `processed_by`）は身分を参照し、
在籍は `t_cast_enrollments.cast_id → t_casts.id` と `t_casts.platform_user_id → t_users.id` を経て身分につながる。
監査 FK は各表で最後に宣言し、本人の作成・解決も受諾で身分ロックを得てから行う。これが問題に
ならないのは、監査 FK が身分の行へ要求するのが key share で、それを待たせるのは FOR UPDATE だけだからである。
招待受諾の読み口（`UserRepository#findByEmailForUpdate`）をはじめ、身分の行の明示ロックは FOR NO KEY UPDATE で、
監査列を書く経路を待たせない（事実 5）。身分の行が待ちの結節点になるのは、同じ行を明示的に押さえる・書く
経路どうしの間に限られる。
**身分の行に FOR UPDATE を載せる経路（身分の削除、キー列の更新、native の `for update`）を足すときは、この表を引き直すこと。**

#740 が固定した「キャスト → シフト」はこの規則の一断面である。順序の契約を述べる正本はこの ADR で、
`...ForUpdate` の読み口の Javadoc はその入口を指すだけに留める。

**明示的に行を押さえる経路は、この向きに従う** — 例外は下に窓①として挙げた 2 経路だけで、理由を付けて
残している。破りやすいのは、下流の行を先に押さえてから上流の親を要求する形である。要求が明示ロックなら
逆順に押さえる経路と、INSERT の key share なら上流の DELETE（とその連鎖）と環になる。

## 決定時の経路一覧

**以下の経路数・排他ロック数は決定時の調査記録で、現在の全経路を列挙したものではない。** 三層化後の追加規則は末尾に示す。現在の利用者ロックにはスタッフ・アカウント管理等もあるため、変更時は実装から再棚卸しする。

5 表（`t_cast_enrollments` / `t_shifts` / `t_shift_requests` / `t_attendances` / `t_attendance_corrections`）と、
**外部キーで隣接する表**（`t_stores` / `t_users` / `t_cast_invitations` / `t_orders` / `t_user_stores`）を
書く応用層の経路をすべて挙げ、明示ロック・書き込みが暗黙に要求する親行・削除の連鎖を書き出したもの。
判定の列は上の向きに従うか否かである。

**隣接表まで広げるのが要点である。** 5 表を書かない経路でも、5 表の行を key share で要求すれば対になる —
招待の発行は `t_cast_invitations` しか書かないが、新票の INSERT が `t_cast_enrollments` の key share を要求するため、
档案を消す経路（キャスト削除と、店舗削除の連鎖）と順序を争う。表を 5 表の書き手だけで作ると、この一群がまるごと視野から落ちる。

| 経路 | 明示的に押さえる行 | 暗黙に要求する親行（KS） | 削除の連鎖 | 判定 |
| --- | --- | --- | --- | --- |
| `CastService#create` | — | stores | — | 順路 |
| `CastService#update` | — | （FK 列を変えない） | — | 順路 |
| `CastService#delete` | casts（DELETE 自身） | — | invitations → orders 検査 → shifts（さらに shift_requests を SET NULL・attendances を検査）→ shift_requests → attendances 検査 | 順路 |
| `CastInvitationService#issue`（発行・再発行） | **stores** → **casts** | stores, casts（新票の INSERT） | — | **本票で修正** |
| `CastInvitationAcceptanceService#acceptAsNewUser` | **stores** → **casts** → invitations | users（档案の紐づけ）、stores・users（身分の所属店舗） | — | **本票で修正** |
| `CastInvitationAcceptanceService#acceptAsExistingUser` | **stores** → **casts** → invitations → users | users（档案の紐づけ）、stores・users（所属店舗の追加） | — | **本票で修正** |
| `ShiftService#create` | — | stores, casts, users | — | 順路 |
| `ShiftService#update` | casts（付け替え時）→ shifts | casts, users | — | 順路（#740） |
| `ShiftService#changePublication` | — | users | — | 順路 |
| `ShiftService#delete` | shifts | — | shift_requests を SET NULL → attendances 検査 | 順路 |
| `ShiftRequestService#approve`（NEW） | — | stores, casts, shifts, users | — | 順路 |
| `ShiftRequestService#approve`（CHANGE） | shifts | users（申請行の書き込みは取引の終わりまで遅れる） | — | **本票でテストに固定** |
| `ShiftRequestService#decline` | — | users | — | 順路 |
| `CastShiftRequestService#submit` | — | stores, casts | — | 順路 |
| `CastShiftRequestService#submitChange` | —（対象シフトを押さえずに読む） | stores, casts, shifts | — | 順路・**窓②** |
| `AttendanceService#record` | casts → shifts | **stores**, casts, shifts, users | — | **窓①** |
| `AttendanceService#correct` | shifts | **stores**, attendances, users | — | **窓①** |
| `AttendanceService#cancel` | — | users | — | 順路 |
| `PlatformStaffService#create` / `#update` | — | stores, users（所属店舗） | — | 順路（5 表に触れない） |
| `StoreRegistryService#delete` | stores（DELETE 自身） | — | 店舗スコープ表すべてへ CASCADE（user_stores → … → casts → shifts → …）、attendances と attendance_corrections は検査 | 順路・**窓③** |

## 対ごとの洗い出し

待ちの結節点になれる行は前述の 3 通りなので、順序を作りうる経路の対も次の 3 群に尽きる。この 3 群を
尽くせば洗い出しは完全である。

### (i) 明示ロックの読み口を 2 つ以上使う経路どうし

| 経路 | 取る順 |
| --- | --- |
| `AttendanceService#record` | casts → shifts |
| `ShiftService#update`（付け替え時） | casts → shifts |
| `CastInvitationService#issue` | stores → casts |
| `CastInvitationAcceptanceService#acceptAsNewUser` | stores → casts |
| `CastInvitationAcceptanceService#acceptAsExistingUser` | stores → casts → users |

1 つしか使わない経路（`correct` / `approve`(CHANGE) / `ShiftService#delete` はいずれも shifts）は、それだけ
では順序を作らない。同じ組を逆順に取る対は無い — `{casts, shifts}` は 2 経路とも casts → shifts、
`{stores, casts}` は 3 経路とも stores → casts、`{casts, users}` は 1 経路のみである。**環なし。**

なお受諾が取る stores は key share（`StoreRepository#lockAgainstDeletion`）で、阻むのは店舗の削除だけである。
待ちの結節点にはならないが、順序には参加する。

### (ii) DELETE の 3 経路 × 他のすべて

- **`ShiftService#delete`**（shifts を押さえ、shift_requests・attendances へ届く）。shift_requests や
  attendances を押さえてから shifts を欲しがる経路は無い — `approve`(CHANGE) と `correct` はどちらも
  shifts が先で、`cancel` は shifts を要らない。`submitChange` の INSERT はシフト行に key share を要求
  するので相互排他になるが、新しい申請行は他取引から見えないため削除側がそこで待つことも無い。**環なし。**
- **`CastService#delete`**（casts を押さえ、invitations・orders・shifts・shift_requests・attendances へ
  届く）。これらを押さえてから casts を欲しがっていたのが招待受諾で、**本票で直した**。記録と付け替えは
  casts が先（#740）。受注の担当付け替えは受注行を FOR NO KEY UPDATE で持つが、キャスト削除の NO ACTION
  検査は FOR KEY SHARE なので衝突しない — 待ちは「付け替えが削除を待つ」の片側通行だけで環にならず、
  削除が先に通れば付け替えは外部キー違反で落ちる（正しい結末である）。**修正後は環なし。**
- **`StoreRegistryService#delete`**（stores を押さえ、店舗スコープ表すべてへ届く）。下流を押さえてから
  stores の key share を要求していた経路が 4 本あった。招待受諾の 2 本は**本票で直した**（店舗行を先に
  押さえる）。実績の記録・訂正の 2 本は **窓①**として残す。

発行と受諾は同じ档案の招待行を書き合う。発行は旧票の失効を先に済ませ、档案は新票の INSERT の key share で
後から要求していた。受諾が档案を握るのは明示ロック（FOR NO KEY UPDATE）で、この key share を待たせないので、
再発行と受諾だけでは環にならない（事実 5）。逆順が環になる相手は档案を消す経路（キャスト削除と、店舗削除の
連鎖）で、それを断つために**本票で档案を先に押さえるよう直した**。

### (iii) 既存の行を 2 つ以上書く経路どうし

FOR NO KEY UPDATE どうしも衝突するので、UPDATE だけでも順序は生まれる。5 表のうち既存行を 2 つ以上書く
経路は 3 本しかない。

| 経路 | 書く行の組 | 組を並べているもの |
| --- | --- | --- |
| `ShiftRequestService#approve`（CHANGE） | shifts, shift_requests | shifts の明示ロック（先に取る） |
| `CastInvitationAcceptanceService#acceptAs*` | casts, invitations, users | casts の明示ロック（先に取る） |
| `CastInvitationService#issue` | invitations（旧票の失効） | casts の明示ロック（先に取る） |
| `AttendanceService#correct` | attendances（＋ shifts を押さえるだけ） | shifts の明示ロック（先に取る） |

いずれも組の順序は先に取る明示ロックで決まっており、(i) で洗った順と同じである。残りの経路
（`cancel` / `decline` / `changePublication` / `CastService#update` / `ShiftService#update`）は既存行を
1 つしか書かないので、それだけでは順序を作らない。**環なし。**

## 残す窓

**窓①: 店舗削除 × 実績の記録・訂正。** 記録と訂正はキャスト・シフトを押さえてから実績（訂正履歴）行を
建て、その INSERT が店舗行に key share を要求する。一方で店舗削除は店舗行を押さえてから配下へ連鎖する
ので、向きが逆で形の上では環である。

同じ形が招待受諾にもあった（身分の所属店舗 `t_user_stores` の INSERT が店舗行を要求する）。**そちらは
閉じた** — 受諾は既に store モジュールを参照しており、配下を押さえる前に店舗行を
`FOR KEY SHARE` で押さえるだけで揃う（`StoreRepository#lockAgainstDeletion`）。準備中の店舗に
キャストを招くのは通常の段取りなので、その最中に店舗を消す並びは十分起こりうる。

実績側を閉じないのは現実性が桁違いに低いためである。店舗削除は準備中かつ記録ゼロが条件で、営業して
いない店舗に当日実績は建たない — 成立には「記録ゼロと判定された店舗へ、判定と DELETE の間に実績が
建つ」が要る。加えて shift モジュールから店舗表を押さえる経路を新たに通し、記録・訂正のたびに問い合わせを
1 本増やすことになる。**代価に見合わないと判断して残す。** 当たった場合の結末は、双方が業務上そもそも
両立しない操作であるところ、片方が deadlock（500）を受け取ることに留まる。

**窓②: 変更申請の提出が対象シフトを押さえない。** 権威的な判定は承認側（ロック内）にあり、提出面は
助言的である。押さえても「承認できない申請が inbox に残る」窓は閉じない — 実績は提出が成功した後の
任意の時点で記録されうるからで、それが #732 で三面（提出・承認・承認可否導出）を要求した理由でもある。
押さえない方を残す。

**窓③: 店舗削除の前置判定と DELETE の間。** 判定は行を押さえずに読む。店舗行を押さえてから判定し直せば
閉じるが、窓①の環は消えない（向きの問題であって、押さえる時点の問題ではない）。準備中かつ記録ゼロの
店舗に並行して記録が建つ想定が現実的でないため、閉じずに残す。

## 帰結

- 招待受諾は店舗行 → 档案（キャスト行）→ 招待行の順に押さえる。档案が招待の後だったためキャスト削除
  （キャスト行 → 招待行へ CASCADE）と環になり、店舗行を取っていなかったため店舗削除とも環になっていた。
  順序そのものは `CastInvitationAcceptanceLockOrderIntegrationTest` が固定する。在籍行を外から押さえ、受諾がそこで
  待っている間に、店舗行は押さえ済み・招待行は未着手であることを見る。
- 承認は申請行を書く前に対象シフトを押さえる。この順序は「申請行の書き込みが取引の終わりまで遅れる」
  ことでしか保たれておらず、間に申請行を触る問い合わせが挟まれば Hibernate が先に流して黙って逆転する。
  実装は動かさず、順序を `ShiftChangeApprovalLockOrderIntegrationTest` で固定した。申請行を外から押さえ、承認が
  そこで待っている間に、対象シフト行が押さえ済みであることを見る。
- 順序を直したときの固定は、**「待つかどうか」では書けない**。握る側が FOR UPDATE（削除の連鎖や、テストが
  外から掛ける素の `for update`）なら、逆順の実装でも外部キー検査で結局待つためである。押さえた行の隣を
  `FOR UPDATE NOWAIT` で試し、`55P03`（lock_not_available）で落ちるか否かで分ける
  （`OrderCustomerLockOrderIntegrationTest` が先例）。
- **表の範囲は 5 表の書き手ではなく、5 表と外部キーで隣接する表の書き手である。** 隣接表しか書かない経路でも、
  その書き込みが 5 表の行に key share を要求すれば、その行を消す経路と順序を争う。招待の発行がまさにそれで、5 表の書き手だけを
  数えていた最初の版では落ちていた。
- 5 表に外部キーを足す・削除規則を変えるときは、この表の該当行を書き直す。特に **NO ACTION から CASCADE
  へ変える**と、その表が上流の削除の到達先に加わり、下流で明示ロックを取る経路と新しい対ができる。
  新しく `@Lock(PESSIMISTIC_WRITE)` の読み口を足すときも同じで、「対ごとの洗い出し」の 3 群を引き直す。
- 一意索引を**部分**にすると、そのキー列を変える UPDATE は FOR UPDATE ではなく FOR NO KEY UPDATE に
  落ちる（事実 3）。同時実行の強さが変わるので、部分化は一意性の話だけでは決められない。

## キャスト三層下の追加の順序

在籍を参照するシフト・受注・招待は t_cast_enrollments に留まり、公開プロフィールと履歴二表はその子となる。本人 t_casts は店舗削除の連鎖に含めず、ユーザーとの FK および在籍からの FK は NO ACTION で保護する。

定義の削除と custom fields 値の編集は店舗行の FOR NO KEY UPDATE → 在籍 → プロフィールの順で直列化する。招待受諾の店舗 FOR KEY SHARE とは競合せず、本人の resolve-or-create は既存のユーザー行ロック後に行う。既存の店舗 → 在籍 → 招待 → ユーザーの順序を逆転させない。三層の帰属は ADR 0026 を参照する。

指名を書き込む受注作成・指名差し替え・申請確定と会員申請の受付は、店舗の FOR KEY SHARE → 対象店舗の在籍の FOR NO KEY UPDATE → 顧客参照の解決 → 受注・申請の書き込みの順を守る。在籍状態はロック後に検証し、取引の確定まで保持することで停止・退店との競合を直列化する。候補一覧はロックせず、新しい指名を立てない既存受注の据え置き編集にはこの検証を課さない。

## 顧客と受注の順序

受注は顧客を参照するので、向きは **顧客 → 受注** である。受注より先に在籍を押さえる上の規則と合わせて、
受注まわりの経路が明示的に押さえる順は次のひとつに揃う。

```
店舗（FOR NO KEY UPDATE）→ 申請 → 指名の在籍 → 顧客（複数なら ID の昇順）→ 受注（作成では再提供の元受注）
  → サービス項目 → 伝票トークン → 会員 → 台帳の加算ロット
```

### 前提にする事実（実測）

明示ロックの読み口が載せるのは FOR NO KEY UPDATE である（冒頭の事実 5）。したがって明示ロックどうしは
衝突するが、子表の INSERT が親行へ要求する key share とは衝突しない。

顧客行に FOR UPDATE の強さを載せるのは、統合が墓標に `merged_into_id` を書く UPDATE と顧客の DELETE である。
`merged_into_id` から作る生成列 `alive` が一意制約 `uq_t_customers_id_alive` のキー列なので、この UPDATE は
キー列の更新になる（同じ形の表で、key share を握られた行への `merged_into_id` の UPDATE は待ち、ほかの列の
UPDATE は待たないことを確かめた）。

### 経路一覧

| 経路 | 明示的に押さえる順 | 判定 |
| --- | --- | --- |
| `CustomerMergeService#merge` / `#preview` | 顧客 2 行（ID 昇順）→ 両顧客の受注すべて → 会員 | 順路 |
| `OrderService#update` / `#previewUpdate` | 店舗 → 在籍（指名を差し替えるとき）→ 今の顧客と選び直した顧客（ID 昇順）→ 受注 → サービス項目 | 順路 |
| `OrderService#complete` | 店舗 → 顧客 → 受注 → サービス項目 → 会員 → 加算ロット | 順路 |
| `OrderService#completionPreview` | 店舗 → 顧客 → 受注 → サービス項目（会員と加算ロットは押さえずに読む。試算の間も残高は動きうる） | 順路 |
| `OrderService#create` / `#previewCreate` | 店舗 → 在籍 → 顧客 → 再提供の元受注 → サービス項目 | 順路 |
| `OrderService#confirmApplication`（ゲスト） | 店舗 → 申請 → 在籍 → 顧客 → サービス項目 | 順路（既存の受注行を持たない） |
| `OrderService#confirmApplication`（会員） | 店舗 → 申請 → 在籍 → サービス項目 → 顧客（`CustomerReferenceResolver`、待つ） | 受注行を持たない |
| `OrderService#previewConfirmation`（ゲスト） | 店舗 → 申請 → 在籍 → 顧客 → サービス項目 | 順路（既存の受注行を持たない） |
| `OrderService#cancel` / `#start`、`OrderCorrectionService#correct` / `#preview` | 店舗 → 受注 | 顧客を取らない |
| `OrderCorrectionService#invalidateCompletion`、`OrderAttributionService#reissueReceiptToken` | 受注 → 伝票トークン | 顧客を取らない |
| `OrderAttributionService#invalidate` | 受注 | 顧客を取らない |
| `OrderPointRollbackService#rollback` | 受注 → 伝票トークン → 会員（ID 昇順）→ 加算ロット | 顧客を取らない |
| `OrderAttributionCorrectionService#correct` | 受注 → 会員 → 加算ロット | 顧客を取らない |
| `MemberReceiptClaimService#claim` | 伝票トークン → 会員 → 加算ロット（受注行は押さえない） | 顧客を取らない |
| `OwnServiceConditionService#decide` | 店舗 → サービス項目 → 未完了の受注（ID 昇順） | サービス項目と受注が逆順（下記） |
| `CustomerMemberLinkService#link` / `CustomerPointService#adjust` | 顧客 → 会員 → 加算ロット | 受注を取らない |
| `CustomerContactService`、`CustomerMemberLinkService#unlink`、`CustomerService#delete` | 顧客 | 受注を取らない |
| `MemberWithdrawalService` | 会員 → 加算ロット → 申請（**待たない**） | 顧客も受注も取らない |

書き込みが暗黙に要求する親行の key share は、この一群では次のとおりで、どれも環を作らない。

- **受注の INSERT / `customer_id` の UPDATE → 顧客行**。衝突する相手は墓標への書き込みと顧客の DELETE だけで、
  編集・作成・確定は、自分が押さえた顧客か、挿入したばかりの顧客にしか書かない。
- **受注の INSERT / `cast_id` の UPDATE → 在籍行**、**受注・申請・連絡先・関連・台帳の INSERT → 店舗行**。
  衝突する相手は在籍・店舗の DELETE と、店舗の略称（一意キー）の変更である（店舗削除との窓は上の窓①と同じ形）。
  略称の変更は店舗行だけを持ち、顧客行も受注行も待たない。
- **伝票トークン・帰属・台帳の INSERT → 受注行**、**関連・帰属・台帳の INSERT → 会員行**。受注行に FOR UPDATE の
  強さを載せる経路は店舗削除の連鎖だけで、会員行に FOR UPDATE を載せる読み口（native の
  `MemberRepository#lockIdForBalanceConfirmation`）を通る経路は会員 → 加算ロットの順で揃っている。

受注行を持ったまま顧客行を**待つ**経路は無い。顧客行を持ったまま受注行を待つのは統合と、編集・完了・その試算、
それに再提供の作成とその試算（待つのは元受注）で、いずれも顧客が先である。申請行を持ったまま顧客行を待つのは
ゲスト申請の確定とその試算だが、顧客行を持ったまま申請行・在籍行・店舗行の FOR NO KEY UPDATE を待つ経路は無い —
申請表は顧客も連絡先も参照せず、customer モジュールはこの 3 表を押さえない。**環なし。**

### 既存の受注を扱う経路の入口

編集・完了とそれぞれの試算は、受注を押さえる前に押さえる先（顧客・指名）を知る必要がある。そこで受注を
ロックせずに顧客 ID と指名を読み、在籍 → 顧客 → 受注の順に押さえてから、押さえた受注が読んだ時と同じ行を
指しているかを確かめる（`OrderService#lockOrder`）。違っていれば、待つ間に統合か別の編集が確定している。
どちらも受注の版を上げるので、版の食い違いとして返す。読んだ時点で版が要求と違う場合は、何も押さえずに
同じ食い違いを返す — 古い画面からの要求が、統合を待ったり統合済みの顧客を名指して 404 になったりしない。

- **読むのは値だけで、実体は読み込まない。** 先に実体を永続化文脈へ入れると、後のロック付きの読みは古い状態を返す。
- **押さえた顧客が墓標なら、次の行を待たずに返す。** 統合は 2 行と受注を押さえた後で、被統合行を指す墓標の
  統合先を書き換える。墓標を握ったまま受注行を待つと、その統合と待ちが環になる。
- **顧客 2 行は ID の昇順**で押さえる。統合（`lockBothInIdOrder`）と同じ順である。

### 作成と申請の確定の入口

受注の作成・ゲスト申請の確定とそれぞれの試算は、押さえる先（指名・顧客・再提供の元受注）がすべて要求に載っているので、
受注を先に読む段は要らない。在籍 → 顧客 → 元受注の順にそのまま押さえる（`OrderService#lockSelectedCustomer`）。

- **押さえた顧客が墓標なら、元受注を待たずに 404 で返す。** 理由は上の入口と同じで、墓標を握ったまま受注行を待つと
  その墓標の統合先を書き換える統合と環になる。判定は `CustomerRepository#isMerged` で行う（待った後に押さえた実体は
  古い状態を返しうる）。
- **顧客の新規登録は挿入なので、検証の後に置く。** 先に動かすのは既存の顧客の行ロックだけである。
- `GuestContactImports` は同じ顧客を取り込みの内側でもう一度押さえる。先に押さえた行か挿入したばかりの行なので待たない。

### 待たない取得を残す経路

- **`CustomerReferenceResolver#lockWithoutWaiting`**（会員申請の確定が通る口）: 顧客どうしの環（墓標 → 統合先）を
  避けるもので、受注との順序では解けない。顧客行の待たない取得はこの 1 本だけである。

### 残す逆順

- **サービス項目と受注**: 編集・完了は受注 → サービス項目、`OwnServiceConditionService#decide` はサービス項目 →
  受注と逆である。どちらも店舗行の FOR NO KEY UPDATE を最初に取るので、同じ店舗の中で直列化され環にならない。
  **この対は店舗のロックに依存している** — どちらかの経路から店舗のロックを外すときは引き直す。

### 帰結

- 受注の作成・編集・完了とゲスト申請の確定（それぞれの試算を含む）は、顧客行が使用中のとき拒否されず**待つ**。
  待つのは店舗行を取った後なので、統合が確定するまで、店舗行を FOR NO KEY UPDATE で取る操作（受注の作成・編集・
  完了・取消・訂正、キャストとサービスの設定）がすべて後ろに並ぶ。統合は短いトランザクションであり、拒否して
  送り直させるよりも待たせる方を選んだ。
- 待った結果、名指した顧客が墓標になっていたときの応答は経路で分かれる。作成・確定とその試算、編集で選び直した
  顧客は 404「顧客が見つかりません」、既存の受注が指していた顧客は版の食い違いである。
- 順序の固定は `OrderCustomerLockOrderIntegrationTest` が持つ。顧客行を外から押さえ、経路が顧客行で待っている間に
  受注行（作成では元受注）が `FOR UPDATE NOWAIT` で取れ、指名の在籍行は取れない（`55P03`）ことを見る。店舗の
  ロックは模擬にしてある — 実物は同じ店舗の操作を先に直列化するので、顧客行での待ちが観測できない。
- 受注行を押さえてから顧客行を取る経路を足すときは、待たない取得にするか、これらの入口と同じ形に直す。

