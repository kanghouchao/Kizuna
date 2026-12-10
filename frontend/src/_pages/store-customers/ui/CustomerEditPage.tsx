'use client';

import { useRouter, useParams } from 'next/navigation';
import { CustomerForm, CustomerFormData, toCustomerRequest } from './CustomerForm';
import { CustomerContactsSection } from './CustomerContactsSection';
import { MemberLinkSection } from './MemberLinkSection';
import { MergeHistorySection } from './MergeHistorySection';
import { customerApi } from '@/entities/customer';
import { ORDER_STATUS_LABELS, orderApi } from '@/entities/order';
import { notify } from '@/shared/notify';
import { hasPermission, useCurrentStoreId, useMe } from '@/entities/user';
import { getApiErrorMessage, storePath, useResource, useVersionedWrite } from '@/shared/lib';
import {
  RegionError,
  VersionConflictNotice,
  Table,
  TableBody,
  TableCard,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/shared/ui';

/** 顧客編集ページ（プロフィール編集 + 注文履歴） */
export default function CustomerEditPage() {
  const storeId = useCurrentStoreId();
  const params = useParams();
  const id = params.id as string;
  const router = useRouter();
  const {
    data: customer,
    isLoading,
    failure,
    reload: reloadCustomer,
  } = useResource(() => customerApi.get(id), [id]);
  // 統合済みの旧 ID で開かれたときだけ、以後の読み書きを応答の id（＝統合先）へ向ける。URL の id の
  // まま続けると、表示は存続行なのに附属区画と保存だけが墓標を相手にする。差し替えの条件を
  // 「この URL の旧 ID に対する応答であること」に限るのは、顧客を切り替えた直後にまだ前の顧客が
  // 残っている一瞬に、前の顧客へ向けてしまわないため。
  const resolvedId = customer?.merged_from_id === id ? (customer.id ?? id) : id;
  // 注文履歴は附属区画。プロフィールの取得とは独立に取り、独立に再試行できる
  const {
    data: ordersData,
    isLoading: ordersLoading,
    failure: ordersFailure,
    reload: reloadOrders,
  } = useResource(
    () =>
      orderApi
        .list({ customer_id: resolvedId, size: 20, sort: 'businessDate,desc' })
        .then(page => page.rows),
    [resolvedId]
  );
  const orders = ordersData ?? [];
  const writer = useVersionedWrite(reloadCustomer);
  // 権限による UI 出し分け（強制はサーバ側 @PreAuthorize — ここは導線の表示制御のみ）。
  // /me の取得前・失敗時は導線を出さない（fail-closed）。
  const canMerge = hasPermission(useMe().me, 'CUSTOMER_MERGE');

  const handleSubmit = (data: CustomerFormData) => {
    if (!customer) return;
    const profile = toCustomerRequest(data);
    delete profile.contacts;
    return writer.write(() => customerApi.update(resolvedId, profile, customer.version), {
      success: '顧客情報を更新しました',
      failure: (error, kind) => {
        if (kind === 'conflict')
          notify.warning(getApiErrorMessage(error, '他の操作で更新されたため保存できませんでした'));
        else notify.error('顧客情報の更新に失敗しました');
      },
      onSuccess: () => router.push(storePath(storeId, '/customers')),
    });
  };

  if (isLoading) {
    return <div className="p-8 text-center text-muted-foreground">読み込み中...</div>;
  }

  // 取得できなかったこの頁自身が失敗を名乗るので、一覧へ送り返さない — 離脱すると説明責任が
  // 着地先へ移り、開いていた頁で再試行できなくなる。`!customer` は型の絞り込み — 中身の
  // 無い応答はフックが失敗へ倒すので、ここには失敗の姿として届く
  if (failure !== null || !customer) {
    return (
      <div className="space-y-6">
        <h1 className="text-2xl font-bold text-foreground">顧客編集</h1>
        {failure === 'notFound' ? (
          // 404 は何度押しても取れない。再試行ではなく一覧への導線だけを出す
          <RegionError
            message="この顧客は見つかりませんでした"
            fallback={{ href: storePath(storeId, '/customers'), label: '顧客一覧へ' }}
          />
        ) : (
          <RegionError
            message="顧客情報の取得に失敗しました"
            onRetry={() => void writer.reload()}
          />
        )}
      </div>
    );
  }

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-bold text-foreground">顧客編集</h1>
        <p className="text-sm text-muted-foreground mt-1">
          「{customer.name}」の情報を編集します。
        </p>
      </div>

      <CustomerForm
        initialData={{
          name: customer.name,

          address: customer.address || '',
          building_name: customer.building_name || '',
          landmark: customer.landmark || '',
          classification: customer.classification || '',
          has_pet: customer.has_pet ?? false,

          usage_areas: customer.usage_areas || '',
          ng_type: customer.ng_type || '',
          ng_content: customer.ng_content || '',
        }}
        onSubmit={handleSubmit}
        busy={writer.busy}
        locked={writer.conflict}
      />
      {writer.conflict && (
        <VersionConflictNotice busy={writer.busy} onLoad={() => void writer.reload()} />
      )}

      {/* 顧客が変わったら区画ごと作り直す。中の履歴はページで辿る読み口で、マウント時にしか
          取りに行かない — 同じ画面位置で [id] だけが変わる遷移では前の顧客の行が残る。
          入力途中の会員コードも同時に捨てる。 */}
      <CustomerContactsSection key={`contacts-${resolvedId}`} customerId={resolvedId} />
      <MemberLinkSection key={`member-link-${resolvedId}`} customerId={resolvedId} />

      {/* 統合履歴は統合権限を持つ者だけの読み口なので、持たない利用者には区画ごと出さない。
          出したままにすると必ず 403 になる区画が居座る（強制はサーバ側 @PreAuthorize）。 */}
      {canMerge && (
        <MergeHistorySection key={`merge-history-${resolvedId}`} customerId={resolvedId} />
      )}

      {/* 注文履歴 */}
      <TableCard>
        <div className="border-b bg-muted/50 px-6 py-4">
          <h2 className="text-lg font-medium text-foreground">注文履歴</h2>
        </div>
        {ordersLoading ? (
          <div className="p-8 text-center text-muted-foreground">読み込み中...</div>
        ) : ordersFailure !== null ? (
          // 「注文履歴がありません」と言い切ると、読めなかっただけの状態が事実に化ける。
          // 失敗を名乗るのはこの区画だけで、頁の他の部分は編集できるまま残る
          <RegionError
            message="注文履歴の取得に失敗しました"
            onRetry={() => void reloadOrders()}
            className="justify-center p-8"
          />
        ) : orders.length === 0 ? (
          <div className="p-8 text-center text-muted-foreground">注文履歴がありません</div>
        ) : (
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>営業日</TableHead>
                <TableHead>キャスト</TableHead>
                <TableHead>コース</TableHead>
                <TableHead>使用ポイント</TableHead>
                <TableHead>ステータス</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {orders.map(order => (
                <TableRow key={order.id}>
                  <TableCell className="text-foreground">{order.business_date}</TableCell>
                  <TableCell className="text-muted-foreground">{order.cast_name || '-'}</TableCell>
                  <TableCell className="text-muted-foreground">
                    {order?.course?.duration_minutes != null
                      ? `${order?.course?.duration_minutes}分`
                      : '-'}
                    {(order.extension_minutes ?? 0) > 0 && ` (+延長${order.extension_minutes}分)`}
                  </TableCell>
                  <TableCell className="text-muted-foreground">{order.used_points}</TableCell>
                  <TableCell className="text-muted-foreground">
                    {order.completion_invalidated
                      ? '誤完了・無効化済み'
                      : order.status
                        ? ORDER_STATUS_LABELS[order.status]
                        : '-'}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
      </TableCard>
    </div>
  );
}
