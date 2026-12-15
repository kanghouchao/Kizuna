'use client';

import { useState } from 'react';
import { useParams, useSearchParams } from 'next/navigation';
import { OrderApplicationDetail, orderApplicationApi } from '@/entities/order';
import { useCurrentStoreId, useStoreContext } from '@/entities/user';
import { getApiErrorMessage, useKeyedResource, useVersionedWrite } from '@/shared/lib';
import { notify } from '@/shared/notify';
import { RegionError } from '@/shared/ui';
import { toApplicationConfirmationBody } from '../lib/orderFormAssembly';
import { orderListHref } from '../lib/orderListHref';
import { OrderForm, type OrderFormData } from './OrderForm';
import { INPUT_KEPT_MESSAGE, LATEST_LOADED_MESSAGE } from './orderStaleMessages';
import { useOrderConfirmation } from './useOrderConfirmation';
import { settleStalePreview, writeOrder } from './useStaleOrderInput';

export default function OrderApplicationConfirmPage() {
  const id = useParams().id as string;
  const storeId = useStoreContext().currentStoreId;
  return <ApplicationConfirm key={`${storeId}:${id}`} id={id} />;
}

/**
 * 予約申請の確定。確定は申請内容を事前入力した受注の作成操作で、受注作成と同じフォームを使い、送信先だけが
 * 申請確定の端点になる。ここに無い項目（割引・キャリアなど）は、確定後の受注を汎用更新で整える。
 */
function ApplicationConfirm({ id }: { id: string }) {
  const storeId = useCurrentStoreId();
  // 一覧から渡された検索条件。戻る・確定後の遷移で同じ条件の作業キューへ帰る
  const backHref = orderListHref(storeId, useSearchParams().toString());
  const confirmation = useOrderConfirmation(id);
  const {
    data: application,
    failure,
    isLoading,
    reload,
  } = useKeyedResource<OrderApplicationDetail>(['orderApplication', storeId, id], () =>
    orderApplicationApi.detail(id)
  );
  const writer = useVersionedWrite(reload);
  // フォームは申請から播く。外すと播き直されて入力が消えるので、入力を残す取り直しでは、取得に失敗しても
  // 直前に読めた申請で出し続ける。取り直せたら畳む
  const [kept, setKept] = useState<OrderApplicationDetail | null>(null);
  // 送った版が古い（412）と分かった申請。入力は操作者が読み込みを選ぶまで残し、その間は確定を塞ぐ。
  // 読めた姿そのものに付けるので、読み込めたときだけ外れる
  const [staleApplication, setStaleApplication] = useState<OrderApplicationDetail | null>(null);
  const stale = application !== null && staleApplication === application;

  const markStale = () => {
    setStaleApplication(application);
    notify.warning(
      'この予約申請は他の操作で更新されたため、このままでは確定できません。入力中の内容は画面に残しています'
    );
  };
  // 取り直しは取得に失敗しても正常に終わる。読めたかどうかは結果で見分け、案内は読めたときだけ出す
  const reloadApplication = async () => {
    const result = await writer.reload();
    const loaded = result.status === 'success' && result.isCurrent();
    if (loaded) setKept(null);
    return loaded;
  };
  const loadLatest = async () => {
    setKept(null);
    if (await reloadApplication()) notify.success(LATEST_LOADED_MESSAGE);
  };
  const reloadKeepingInput = async () => {
    setKept(application);
    if (await reloadApplication()) notify.success(INPUT_KEPT_MESSAGE);
  };

  const submit = async (data: OrderFormData) => {
    if (!application || stale) return;
    const version = application.version;
    const request = toApplicationConfirmationBody(data, !application.requester_member_code);
    let token: string | null;
    try {
      token = await confirmation.confirm(() =>
        orderApplicationApi.previewConfirmation(id, version, request)
      );
    } catch (error) {
      // 試算が版の食い違いで止まったときだけここへ来る
      await settleStalePreview(error, { onStale: markStale, onLoadLatest: loadLatest });
      return;
    }
    if (!token) return;
    await writeOrder(
      writer,
      () => orderApplicationApi.confirm(id, version, { ...request, confirmation_token: token }),
      {
        success: '予約を確定しました',
        // 指名の再検証や失効など、サーバは対処方法を含む文言を返す。汎用文言に潰さない
        failure: error => notify.error(getApiErrorMessage(error, '予約の確定に失敗しました')),
        // 履歴を置き換え、戻るで処理済みの申請の画面へ帰らないようにする
        successTo: { replace: backHref },
      },
      { onStale: markStale, onReload: reloadKeepingInput }
    );
  };

  const fallback = { href: backHref, label: 'オーダー一覧へ' };
  const shown = application ?? kept;
  return (
    <>
      {confirmation.dialog}
      <div>
        <div className="mb-6">
          <h1 className="text-2xl font-bold text-foreground">予約申請を確定</h1>
          <p className="text-sm text-muted-foreground mt-1">
            申請の内容を確認・補正し、料金を確認して受注として確定します。申請の原文は変わりません。
          </p>
        </div>
        {isLoading && !writer.busy && <p>読み込み中...</p>}
        {failure === 'error' && (
          <RegionError
            message="予約申請を取得できませんでした。"
            onRetry={() => void reloadApplication()}
          />
        )}
        {failure === 'notFound' && (
          <RegionError message="予約申請が見つかりません。" fallback={fallback} />
        )}
        {shown &&
          failure !== 'notFound' &&
          // 確定の 404 は受付や顧客の不在でも返る。その取り直しの間もフォームを外さない
          (kept !== null || writer.busy || (!isLoading && !failure)) &&
          // 処理済み・失効の申請はサーバも確定を拒む。フォームを出さずに一覧へ帰す
          (shown.status !== 'PENDING' || shown.expired ? (
            <RegionError
              message="この予約申請は処理済みか失効しているため確定できません。"
              fallback={fallback}
            />
          ) : (
            <OrderForm
              confirming={{ application: shown, backHref }}
              onSubmit={submit}
              busy={writer.busy}
              // 取得できていない間は送る版が無い。押しても何も起きない確定を出さない。
              // 入力を残す取り直しの間（kept）も、古い内容で送らせない
              blocked={stale || writer.conflict || kept !== null || application === null}
              onLoadLatest={stale ? () => void loadLatest() : undefined}
            />
          ))}
      </div>
    </>
  );
}
