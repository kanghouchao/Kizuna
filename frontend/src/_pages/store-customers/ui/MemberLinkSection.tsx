'use client';

import { useState } from 'react';
import { useForm, useWatch } from 'react-hook-form';
import { customerApi } from '@/entities/customer';
import { PointAdjustmentDialog } from './PointAdjustmentDialog';
import { hasPermission, useMe } from '@/entities/user';
import {
  isConflict,
  useListPage,
  useResource,
  useVersionedWrite,
  type WriteOutcome,
} from '@/shared/lib';
import {
  Badge,
  Button,
  ConfirmDialog,
  Input,
  Pager,
  Form,
  FormField,
  FormItem,
  FormLabel,
  FormControl,
  FormMessage,
  Textarea,
  RegionError,
  Table,
  TableBody,
  TableCard,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/shared/ui';

/** 会員コードの桁数（数字のみ）。 */
const MEMBER_CODE_LENGTH = 12;

interface MemberLinkSectionProps {
  customerId: string;
}

/** 実行者と日時を 1 セルにまとめる（どちらも欠けうる — 実行者の削除で名前は NULL になる）。 */
function actorCell(name?: string, at?: string) {
  if (!at) return '-';
  return `${name || '不明'}・${new Date(at).toLocaleString('ja-JP')}`;
}

/** 顧客編集ページの会員紐づけ区画。紐づけ・変更・解除と、その履歴を扱う。 */
export function MemberLinkSection({ customerId }: MemberLinkSectionProps) {
  const canManage = hasPermission(useMe().me, 'CUSTOMER_MANAGE');
  return canManage ? <MemberLinkContent key={customerId} customerId={customerId} /> : null;
}

function MemberLinkContent({ customerId }: MemberLinkSectionProps) {
  // 現況は履歴から推し量らず専用の読み口から取る。未紐づけは 404 で返るので、
  // 「取れなかった」と「紐づいていない」が failure の種別で分かれる。
  const {
    data: activeLink,
    isLoading: isLinkLoading,
    failure: linkFailure,
    reload: reloadLink,
  } = useResource(() => customerApi.memberLink(customerId), [customerId]);
  const {
    rows: history,
    page,
    pageCount,
    total: historyTotal,
    isLoading,
    failed,
    reload,
    onPageChange,
  } = useListPage(page => customerApi.memberLinkHistory(customerId, page));
  // 残高は顧客ではなく紐づく会員の台帳が持つため、紐づけ履歴とは別の読み口から取る
  const {
    data: balance,
    setData: setBalance,
    isLoading: isBalanceLoading,
    failure: balanceFailure,
    reload: reloadBalance,
  } = useResource(() => customerApi.memberPointBalance(customerId), [customerId]);
  const form = useForm({ defaultValues: { member_code: '', operation_reason: '' } });
  const memberCode = useWatch({ control: form.control, name: 'member_code' });
  const operationReason = useWatch({ control: form.control, name: 'operation_reason' });
  const [isConfirmingLink, setIsConfirmingLink] = useState(false);
  const [needsReconfirmation, setNeedsReconfirmation] = useState(false);
  const [isConfirmingUnlink, setIsConfirmingUnlink] = useState(false);
  const [isAdjusting, setIsAdjusting] = useState(false);
  // 権限による UI 出し分け（強制はサーバ側 @PreAuthorize — ここは導線の表示制御のみ）。
  // /me の取得前・失敗時は導線を出さない（fail-closed）。
  const canAdjust = hasPermission(useMe().me, 'POINT_ADJUST');

  // 紐づく先が変われば残高の指す台帳も変わる。履歴と一緒に取り直す
  const reloadAll = async () => {
    void reload();
    await Promise.all([reloadLink(), reloadBalance()]);
  };
  // 紐づけと解除は同じ現況を相手にするので、送信中と競合を共有する
  const writer = useVersionedWrite(reloadAll);

  // 現況と履歴の理由を確認できるまで書き込みを止める。現況の 404 は未紐づけを表す。
  const isLinkReady = !isLinkLoading && (linkFailure === null || linkFailure === 'notFound');
  const canWriteLink = isLinkReady && !isLoading && !failed && !writer.busy && !writer.conflict;

  // 入力は区画のフォームが持ち、現況の取り直しでは消えない。競合ではその場で取り直し、
  // 入力を残したまま現況を確かめ直す案内を出す。解除が名指した紐づけの 404 も同じ案内を出す
  // （取り直しは writer が済ませている）。紐づけの 404 は会員コードの誤りなので含めない
  const reconfirm = async (outcome: WriteOutcome, notFoundIsStale = false) => {
    if (outcome === 'conflict' || (notFoundIsStale && outcome === 'notFound'))
      setNeedsReconfirmation(true);
    if (outcome === 'conflict') await writer.reload();
  };
  // 紐づけの 409 は、画面が見ていた現況（expected_link_id）が変わったときにも返る。
  // 送信中のまま現況を取り直し、確かめ直す案内を出す
  const recheckOnConflict = (error: unknown) => {
    if (!isConflict(error)) return;
    setNeedsReconfirmation(true);
    return writer.reload();
  };

  const handleLink = async () =>
    reconfirm(
      await writer.write(
        () =>
          customerApi.linkMember(customerId, {
            member_code: memberCode,
            expected_link_id: activeLink?.id,
            operation_reason: operationReason.trim() || undefined,
          }),
        {
          success: '会員を紐づけました',
          failure: '会員の紐づけに失敗しました',
          onFailure: recheckOnConflict,
          onSuccess: () => {
            form.reset();
            setNeedsReconfirmation(false);
            return reloadAll();
          },
        }
      )
    );

  const handleUnlink = async () => {
    setIsConfirmingUnlink(false);
    if (!activeLink) return;
    const link = activeLink;
    const outcome = await writer.write(
      () =>
        customerApi.unlinkMember(
          customerId,
          { id: link.id, version: link.version },
          { operation_reason: operationReason.trim() }
        ),
      {
        success: '会員の紐づけを解除しました',
        failure: '会員の紐づけ解除に失敗しました',
        onSuccess: () => {
          form.setValue('operation_reason', '');
          setNeedsReconfirmation(false);
          return reloadAll();
        },
      }
    );
    await reconfirm(outcome, true);
  };

  return (
    <Form {...form}>
      <TableCard>
        <div className="border-b bg-muted/50 px-6 py-4">
          <h2 className="text-lg font-medium text-foreground">会員紐づけ</h2>
        </div>

        <div className="space-y-4 px-6 py-4">
          <div className="flex items-center gap-2">
            {/* 履歴の失敗は下の RegionError が 1 度だけ名乗る。ここに書き足すと、
                回復手段を持たない二つ目の告知になる（残高は別の読み口で、自分の再試行を持つ） */}
            {!isLinkReady ? (
              <span className="text-muted-foreground">
                {isLinkLoading ? '読み込み中...' : '紐づけ状態は不明です'}
              </span>
            ) : activeLink ? (
              <>
                <Badge
                  variant="outline"
                  className="border-transparent bg-success/10 text-success-strong"
                >
                  紐づけ済み
                </Badge>
                <span className="break-all text-foreground">{activeLink.member_code}</span>
              </>
            ) : (
              <span className="text-muted-foreground">未紐づけ</span>
            )}
          </div>

          <div className="flex flex-wrap items-center gap-3">
            <span className="text-muted-foreground">ポイント残高</span>
            {isBalanceLoading ? (
              <span className="text-muted-foreground">読み込み中...</span>
            ) : balanceFailure !== null ? (
              // 読めなかった残高を「—」で描くと、未紐づけ（台帳が無い）と区別できなくなる
              <RegionError
                message="ポイント残高の取得に失敗しました"
                onRetry={() => void reloadBalance()}
              />
            ) : (
              balance !== null && (
                <span className="text-foreground">
                  {/* 未紐づけの顧客には台帳そのものが無い。0 ポイントではないので数を出さない */}
                  {balance.linked && balance.balance !== undefined
                    ? `${balance.balance} ポイント`
                    : '—'}
                </span>
              )
            )}
            {activeLink && canAdjust && (
              <Button variant="outline" size="sm" onClick={() => setIsAdjusting(true)}>
                ポイント調整
              </Button>
            )}
          </div>

          {linkFailure !== null && linkFailure !== 'notFound' && (
            <RegionError
              message="会員の関連状態の取得に失敗しました"
              onRetry={() => void writer.reload()}
            />
          )}
          {needsReconfirmation && (
            <p role="status">
              関連状態が変わりました。最新の状態と理由を確認して、もう一度操作してください。
            </p>
          )}
          <FormField
            control={form.control}
            name="operation_reason"
            rules={{
              validate: value =>
                (!activeLink && !value) || !!value.trim() || '操作理由を入力してください',
              maxLength: { value: 500, message: '操作理由は500文字以内で入力してください' },
            }}
            render={({ field }) => (
              <FormItem>
                <FormLabel>操作理由</FormLabel>
                <FormControl>
                  <Textarea
                    {...field}
                    required={!!activeLink}
                    maxLength={500}
                    disabled={writer.busy}
                  />
                </FormControl>
                <FormMessage />
                <p className="text-sm text-muted-foreground">
                  変更・解除には理由が必要です（500文字以内）。受注の帰属やポイント台帳は変更されません。
                </p>
              </FormItem>
            )}
          />
          <div className="flex flex-wrap items-end gap-2">
            <FormField
              control={form.control}
              name="member_code"
              rules={{
                required: '会員コードを入力してください',
                pattern: { value: /^\d{12}$/, message: '会員コードは数字12桁で入力してください' },
              }}
              render={({ field }) => (
                <FormItem className="w-full md:w-56">
                  <FormLabel>会員コード</FormLabel>
                  <FormControl>
                    <Input
                      {...field}
                      required
                      maxLength={MEMBER_CODE_LENGTH}
                      disabled={writer.busy}
                      placeholder="数字12桁"
                    />
                  </FormControl>
                  <FormMessage />
                </FormItem>
              )}
            />
            <Button
              onClick={async () => {
                if (!(await form.trigger(undefined, { shouldFocus: true }))) return;
                if (activeLink || needsReconfirmation) setIsConfirmingLink(true);
                else void handleLink();
              }}
              disabled={!canWriteLink}
            >
              {activeLink ? '変更する' : history.length > 0 ? '再関連する' : '紐づける'}
            </Button>
            {activeLink && (
              <Button
                variant="outline"
                onClick={async () => {
                  if (await form.trigger('operation_reason', { shouldFocus: true }))
                    setIsConfirmingUnlink(true);
                }}
                disabled={!canWriteLink}
              >
                解除
              </Button>
            )}
          </div>
        </div>

        {isLoading ? (
          <div className="p-8 text-center text-muted-foreground">読み込み中...</div>
        ) : failed ? (
          // 読めなかった履歴を残すと「紐づけ履歴がありません」に化ける。区画自身が失敗を名乗る
          <RegionError
            message="会員紐づけの履歴取得に失敗しました"
            onRetry={() => void writer.reload()}
            className="justify-center p-8"
          />
        ) : history.length === 0 ? (
          <div className="p-8 text-center text-muted-foreground">紐づけ履歴がありません</div>
        ) : (
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead className="whitespace-normal">関連 ID・会員コード・状態</TableHead>
                <TableHead className="whitespace-normal">成立根拠・操作理由・実行者</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {history.map(row => (
                <TableRow key={row.id}>
                  <TableCell className="w-1/4 align-top whitespace-normal break-all text-foreground">
                    <span className="block text-xs">{row.id}</span>
                    <span className="block py-2">{row.member_code}</span>
                    {row.status === 'ACTIVE' ? (
                      <Badge
                        variant="outline"
                        className="border-transparent bg-success/10 text-success-strong"
                      >
                        紐づけ済み
                      </Badge>
                    ) : (
                      <span className="text-muted-foreground">解除済み</span>
                    )}
                  </TableCell>
                  <TableCell className="align-top whitespace-normal break-words text-foreground">
                    <div className="space-y-2 [overflow-wrap:anywhere]">
                      <div>
                        {
                          {
                            MEMBER_CODE: '会員コードの提示',
                            MEMBER_REQUEST: '会員申請',
                            MIGRATION: '移行',
                          }[row.reason]
                        }
                      </div>
                      <div>成立・変更理由: {row.operation_reason || '—'}</div>
                      <div className="text-muted-foreground">
                        紐づけ: {actorCell(row.linked_by_name, row.linked_at)}
                      </div>
                      <div>解除理由: {row.release_reason || '—'}</div>
                      {row.released_at && (
                        <div className="text-muted-foreground">
                          解除: {actorCell(row.released_by_name, row.released_at)}
                        </div>
                      )}
                    </div>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}

        <div className="border-t p-4 empty:hidden">
          <Pager
            page={page}
            pageCount={pageCount}
            total={historyTotal}
            rowCount={history.length}
            disabled={isLoading}
            onPageChange={next => void onPageChange(next)}
          />
        </div>
      </TableCard>

      {/* ダイアログは履歴の再取得で消えないよう外殻の外に置く */}
      <PointAdjustmentDialog
        customerId={customerId}
        open={isAdjusting}
        onClose={() => setIsAdjusting(false)}
        // 応答が調整後の残高を持つので、取り直さず差し替える（読み込み表示で一瞬消えない）
        onAdjusted={setBalance}
      />

      <ConfirmDialog
        open={isConfirmingLink}
        title={activeLink ? '会員の関連を変更しますか？' : '会員を関連付けますか？'}
        description={`${activeLink ? `現在の会員 ${activeLink.member_code} から ` : ''}会員 ${memberCode} に関連付けます。理由: ${operationReason || '指定なし'}`}
        confirmLabel={activeLink ? '変更する' : '紐づける'}
        onConfirm={() => void handleLink()}
        onClose={() => setIsConfirmingLink(false)}
      />
      <ConfirmDialog
        open={isConfirmingUnlink}
        title="会員の紐づけを解除しますか？"
        description={`会員 ${activeLink?.member_code} の関連を解除します。理由: ${operationReason}。履歴は残ります。`}
        confirmLabel="解除する"
        onConfirm={() => void handleUnlink()}
        onClose={() => setIsConfirmingUnlink(false)}
      />
    </Form>
  );
}
