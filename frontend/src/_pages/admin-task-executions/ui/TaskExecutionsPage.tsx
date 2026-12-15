'use client';

import { useId, useRef, useState } from 'react';
import { useForm } from 'react-hook-form';
import { taskExecutionApi, ExecutionSummary } from '@/entities/task-execution';
import {
  createUuid,
  isConflict,
  useListPage,
  useResource,
  useVersionedWrite,
  useWrite,
} from '@/shared/lib';
import { TriangleAlertIcon } from 'lucide-react';
import {
  Badge,
  Button,
  Card,
  Dialog,
  DialogFrame,
  Form,
  FormControl,
  FormField,
  FormItem,
  FormLabel,
  FormMessage,
  Input,
  KeyValueList,
  KeyValueRow,
  Label,
  Pager,
  RegionError,
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
  Table,
  TableBody,
  TableCard,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  Textarea,
} from '@/shared/ui';
import { PageHeader } from '@/widgets/page-header';

const statuses = {
  RUNNING: '実行中',
  SUCCEEDED: '成功',
  FAILED: '失敗',
  INTERRUPTED: '中断確認済み',
};
const statusColors = {
  RUNNING: 'bg-warning/10 text-warning-strong',
  SUCCEEDED: 'bg-success/10 text-success-strong',
  FAILED: 'bg-destructive/10 text-destructive-strong',
  INTERRUPTED: 'bg-muted text-foreground',
};
function Status({ row }: { row: ExecutionSummary }) {
  return (
    <Badge variant="outline" className={`border-transparent ${statusColors[row.status]}`}>
      {statuses[row.status]}
    </Badge>
  );
}
function time(value: string | null) {
  return value ? new Date(value).toLocaleString('ja-JP') : '—';
}

function ExecutionDetail({ id, onChanged }: { id: number; onChanged: (id: number) => void }) {
  const detail = useResource(() => taskExecutionApi.get(id), [id]);
  const form = useForm<{ reason: string }>({ defaultValues: { reason: '' } });
  const { busy, conflict, write, reload } = useVersionedWrite(detail.reload);
  const mutate = async (kind: 'retry' | 'interrupt', version: number, reason: string) => {
    const outcome = await write(
      async () => {
        const result = await taskExecutionApi[kind](id, version, reason);
        // 履歴は詳細の外にある。反映は詳細を閉じると呼ばれないので、応答の直後に取り直す
        onChanged(result.execution.id);
        return result;
      },
      {
        success: kind === 'retry' ? '再試行の結果を記録しました' : '中断を記録しました',
        failure: '操作に失敗しました',
        onSuccess: result => {
          detail.setData(result);
          form.reset();
        },
        // 409 は他の人が先に再試行して、この実行が最新でなくなったときにも返る。詳細を取り直して今の状態を見せる
        onFailure: error => (isConflict(error) ? reload() : undefined),
      }
    );
    // 取り直しの間も詳細と理由の入力は描いたまま（読み込み中の表示は初回だけ）なので、入力を失わずにすぐ取り直せる
    if (outcome === 'conflict') await reload();
  };
  if (detail.isLoading && !detail.data) return <p>読み込み中...</p>;
  if (detail.failure || !detail.data)
    return <RegionError message="実行の詳細を取得できませんでした" onRetry={() => void reload()} />;
  const data = detail.data;
  const row = data.execution;
  return (
    <div className="space-y-6">
      <KeyValueList>
        <KeyValueRow label="状態">
          <Status row={row} />
        </KeyValueRow>
        <KeyValueRow label="処理">{row.task_name}</KeyValueRow>
        <KeyValueRow label="実行主体">{row.service_name}</KeyValueRow>
        <KeyValueRow label="対象期間">
          {row.period_start} ～ {row.period_end}
        </KeyValueRow>
        <KeyValueRow label="試行">
          #{row.id}（{row.attempt_number} 回目）
        </KeyValueRow>
        <KeyValueRow label="元の試行">{data.retry_of ? `#${data.retry_of}` : '—'}</KeyValueRow>
        <KeyValueRow label="開始 / 終了">
          {time(row.started_at)} / {time(row.finished_at)}
        </KeyValueRow>
        <KeyValueRow label="処理件数">{row.processed_count ?? '—'}</KeyValueRow>
        <KeyValueRow label="失敗区分">
          {row.failure_code === 'AUTHORIZATION_DENIED'
            ? '実行主体の権限不足'
            : row.failure_code
              ? '処理失敗'
              : '—'}
        </KeyValueRow>
        <KeyValueRow label="実行キー">{data.logical_key}</KeyValueRow>
        <KeyValueRow label="理由" long>
          {data.reason}
        </KeyValueRow>
      </KeyValueList>
      <Button variant="outline" disabled={busy} onClick={() => void reload()}>
        最新の状態を取得
      </Button>
      {row.id === id && row.status !== 'SUCCEEDED' && (
        <Form {...form}>
          <form
            noValidate
            className="space-y-6"
            onSubmit={form.handleSubmit(values =>
              mutate(row.status === 'RUNNING' ? 'interrupt' : 'retry', row.version, values.reason)
            )}
          >
            <FormField
              control={form.control}
              name="reason"
              rules={{
                required: '理由を入力してください',
                validate: value => value.trim().length > 0 || '理由を入力してください',
                maxLength: { value: 500, message: '500文字以内で入力してください' },
              }}
              render={({ field }) => (
                <FormItem>
                  <FormLabel>操作の理由</FormLabel>
                  <FormControl>
                    <Textarea {...field} maxLength={500} required />
                  </FormControl>
                  <FormMessage />
                </FormItem>
              )}
            />
            {row.status === 'RUNNING' && (
              <p className="text-sm text-muted-foreground">
                実際に動いている処理は中断できません。開始から所定の猶予が経過し、処理が動いていない場合だけ中断として記録できます。
              </p>
            )}
            {/* 取得中の応答は送信の応答より後に届くと setData を上書きするので、取得が済むまで送らない */}
            <Button type="submit" variant="outline" disabled={busy || conflict || detail.isLoading}>
              {busy ? '処理中...' : row.status === 'RUNNING' ? '中断を確認して記録' : '再試行する'}
            </Button>
          </form>
        </Form>
      )}
    </div>
  );
}

const TASK_COPY: Record<string, { label: string; description: string; action: string }> = {
  SERVICE_IDENTITY_CHECK: {
    label: 'サービスIDの実行確認',
    description:
      '選択したサービスIDの現在の権限を確認し、実行履歴に記録します。対象日は確認記録の対象日です。',
    action: '実行確認を記録',
  },
  POINT_EXPIRY: {
    label: '期限切れポイントの記帳',
    description:
      '対象日より前に期限を過ぎた未消費ポイントを記帳します。利用可能な残高は変わりません。本日以前の日付を指定してください。',
    action: '期限切れポイントを記帳',
  },
  POINT_EXPIRY_NOTICE: {
    label: 'ポイント期限前案内の起票',
    description:
      '対象日からシステム設定の日数後に有効期限を迎える未消費ポイントを持つ会員へ、期限日ごとに一通の案内を送信待ちで起票します。送信は業務通知の送信で行われ、業務連絡を許可した会員にだけ届きます。残高は変わりません。本日以前の日付を指定してください。',
    action: '期限前案内を起票',
  },
  APPLICANT_ANONYMIZATION: {
    label: '保持期間を過ぎた応募者の匿名化',
    description:
      '対象日の時点で保持期間を過ぎた終端状態の応募者を、実行するサービスIDの店舗集合内の店舗から匿名化します。個人情報と添付は削除され、元に戻せません。本日以前の日付を指定してください。',
    action: '保持期間を過ぎた応募者を匿名化',
  },
  NOTIFICATION_DELIVER: {
    label: '業務通知の送信',
    description:
      '実行するサービスIDの店舗集合内の店舗と会員宛の、送信予定を過ぎた通知を最大100件、送信器へ引き渡します。対象日は実行記録の日付です。送信結果は店舗の業務通知で確認してください。',
    action: '通知を送信器へ引き渡す',
  },
};

// 定期処理は店舗級のデータを実行するサービス ID の店舗集合で絞るため、どの集合にも無い店舗は処理されない。
function UncoveredStores() {
  const headingId = useId();
  const stores = useResource(taskExecutionApi.uncoveredStores);
  if (stores.failure)
    return (
      <RegionError
        message="サービスIDの店舗集合を確認できませんでした"
        onRetry={() => void stores.reload()}
      />
    );
  if (!stores.data?.length) return null;
  return (
    <section
      aria-labelledby={headingId}
      className="space-y-2 rounded-lg border border-warning/40 bg-warning/10 p-4 text-warning-strong"
    >
      <h2 id={headingId} className="flex items-center gap-2 font-medium">
        <TriangleAlertIcon aria-hidden className="size-5 shrink-0" />
        どのサービスIDの店舗集合にも入っていない店舗があります
      </h2>
      <p className="text-sm">
        これらの店舗の応募者の匿名化と業務通知の送信は、定期処理で行われません。サービスID管理で店舗集合に加えてください。
      </p>
      <ul className="list-disc pl-5 text-sm">
        {stores.data.map(store => (
          <li key={store.id}>{store.name}</li>
        ))}
      </ul>
    </section>
  );
}

function taskLabel(name: string) {
  return TASK_COPY[name]?.label ?? name;
}
export default function TaskExecutionsPage() {
  const list = useListPage(page => taskExecutionApi.list(page));
  const [taskName, setTaskName] = useState('SERVICE_IDENTITY_CHECK');
  const catalog = useResource(taskExecutionApi.taskTypes);
  const taskType = catalog.data?.find(task => task.name === taskName);
  const [candidatePage, setCandidatePage] = useState(0);
  const candidates = useResource(
    taskType ? () => taskExecutionApi.candidates(candidatePage, taskName) : null,
    [candidatePage, taskName, taskType === undefined]
  );
  const [selected, setSelected] = useState<number | null>(null);
  const [detailOpen, setDetailOpen] = useState(false);
  const form = useForm<{ service: string; date: string }>({
    defaultValues: { service: '', date: '' },
  });
  const pending = useRef<{ signature: string; key: string } | null>(null);
  const { busy, write } = useWrite();
  const submit = (values: { service: string; date: string }) => {
    if (!taskType?.manual_allowed) return;
    const signature = JSON.stringify({ ...values, taskName });
    if (pending.current?.signature !== signature)
      pending.current = {
        signature,
        key: createUuid(),
      };
    const logicalKey = pending.current.key;
    return write(
      () =>
        taskExecutionApi.create({
          task_name: taskName,
          logical_key: logicalKey,
          service_user_id: Number(values.service),
          period_start: values.date,
          period_end: values.date,
        }),
      {
        failure: '実行に失敗しました',
        onSuccess: result => {
          pending.current = null;
          setSelected(result.execution.id);
          setDetailOpen(true);
          void list.reload();
        },
      }
    );
  };
  return (
    <div className="space-y-6">
      <PageHeader
        title="処理の実行履歴"
        description="サービスIDによる処理結果を確認し、失敗した処理を理由付きで再試行できます。"
      />
      <UncoveredStores />
      <Card className="p-6 space-y-6">
        <h2 className="text-lg font-medium">処理を実行</h2>
        <div className="max-w-lg space-y-2">
          <Label htmlFor="task-name">処理</Label>
          <Select
            value={taskName}
            disabled={busy || catalog.isLoading}
            items={(catalog.data ?? []).map(task => ({
              value: task.name,
              label: taskLabel(task.name),
            }))}
            onValueChange={value => {
              if (!value) return;
              form.setValue('service', '');
              setCandidatePage(0);
              candidates.setData(null);
              pending.current = null;
              setTaskName(value);
            }}
          >
            <SelectTrigger id="task-name" className="w-full">
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              {(catalog.data ?? []).map(task => (
                <SelectItem key={task.name} value={task.name} disabled={!task.manual_allowed}>
                  {taskLabel(task.name)}
                  {!task.manual_allowed && '（実行権限なし）'}
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
        </div>
        {catalog.failure && (
          <RegionError
            message="処理の一覧を取得できませんでした"
            onRetry={() => void catalog.reload()}
          />
        )}
        {taskType && !taskType.manual_allowed && (
          <p role="status">この処理の手動実行権限がありません。</p>
        )}
        <p className="text-sm text-muted-foreground">
          {(TASK_COPY[taskName] ?? TASK_COPY.SERVICE_IDENTITY_CHECK).description}
        </p>
        {catalog.isLoading || candidates.isLoading ? (
          <p>読み込み中...</p>
        ) : candidates.failure ? (
          <RegionError
            message="実行主体の候補を取得できませんでした"
            onRetry={() => void candidates.reload()}
          />
        ) : (
          <Form {...form}>
            <form
              noValidate
              className="max-w-lg space-y-6"
              onSubmit={event => void form.handleSubmit(submit)(event)}
            >
              <FormField
                control={form.control}
                name="service"
                rules={{ required: '実行主体を選択してください' }}
                render={({ field }) => (
                  <FormItem>
                    <FormLabel>実行主体</FormLabel>
                    <Select
                      items={(candidates.data?.rows ?? []).map(item => ({
                        value: String(item.id),
                        label: item.display_name,
                      }))}
                      value={field.value}
                      onValueChange={value => field.onChange(value ?? '')}
                    >
                      <FormControl>
                        <SelectTrigger className="w-full" ref={field.ref}>
                          <SelectValue placeholder="サービスIDを選択" />
                        </SelectTrigger>
                      </FormControl>
                      <SelectContent>
                        {candidates.data?.rows.map(item => (
                          <SelectItem key={item.id} value={String(item.id)}>
                            {item.display_name}
                          </SelectItem>
                        ))}
                      </SelectContent>
                    </Select>
                    <FormMessage />
                  </FormItem>
                )}
              />
              {candidates.data?.total === 0 && (
                <p className="text-sm text-muted-foreground">
                  選択した処理の権限と実行権限、対象店舗の範囲を持つ、有効なサービスIDがありません。
                </p>
              )}
              {(candidates.data?.pageCount ?? 0) > 1 && (
                <div className="flex items-center gap-3">
                  <Button
                    type="button"
                    variant="outline"
                    disabled={candidatePage === 0}
                    onClick={() => {
                      form.setValue('service', '');
                      setCandidatePage(page => page - 1);
                    }}
                  >
                    前の候補
                  </Button>
                  <span>
                    {candidatePage + 1} / {candidates.data?.pageCount}
                  </span>
                  <Button
                    type="button"
                    variant="outline"
                    disabled={candidatePage + 1 >= (candidates.data?.pageCount ?? 0)}
                    onClick={() => {
                      form.setValue('service', '');
                      setCandidatePage(page => page + 1);
                    }}
                  >
                    次の候補
                  </Button>
                </div>
              )}
              <FormField
                control={form.control}
                name="date"
                rules={{ required: '対象日を入力してください' }}
                render={({ field }) => (
                  <FormItem>
                    <FormLabel>対象日</FormLabel>
                    <FormControl>
                      <Input type="date" required {...field} />
                    </FormControl>
                    <FormMessage />
                  </FormItem>
                )}
              />
              <Button
                type="submit"
                disabled={
                  busy ||
                  !candidates.data?.rows.length ||
                  !taskType?.manual_allowed ||
                  catalog.failure !== null
                }
              >
                {busy
                  ? '実行中...'
                  : (TASK_COPY[taskName] ?? TASK_COPY.SERVICE_IDENTITY_CHECK).action}
              </Button>
            </form>
          </Form>
        )}
      </Card>
      <div className="flex justify-end">
        <Button variant="outline" onClick={() => void list.reload()} disabled={list.isLoading}>
          履歴を更新
        </Button>
      </div>
      <TableCard>
        {list.isLoading ? (
          <p className="p-6">読み込み中...</p>
        ) : list.failed ? (
          <RegionError
            message="実行履歴を取得できませんでした"
            onRetry={() => void list.reload()}
          />
        ) : list.rows.length === 0 ? (
          <p className="p-6 text-muted-foreground">実行履歴がありません</p>
        ) : (
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>処理 / 実行主体</TableHead>
                <TableHead>対象期間</TableHead>
                <TableHead>開始</TableHead>
                <TableHead>状態</TableHead>
                <TableHead>操作</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {list.rows.map(row => (
                <TableRow key={row.id}>
                  <TableCell>
                    <span className="block max-w-64 wrap-anywhere">{taskLabel(row.task_name)}</span>
                    <span className="text-muted-foreground">{row.service_name}</span>
                  </TableCell>
                  <TableCell>
                    {row.period_start} ～ {row.period_end}
                  </TableCell>
                  <TableCell>{time(row.started_at)}</TableCell>
                  <TableCell>
                    <Status row={row} />
                  </TableCell>
                  <TableCell>
                    <Button
                      variant="ghost"
                      onClick={() => {
                        setSelected(row.id);
                        setDetailOpen(true);
                      }}
                    >
                      詳細
                    </Button>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
        <div className="p-4">
          <Pager
            page={list.page}
            pageCount={list.pageCount}
            total={list.total}
            rowCount={list.rows.length}
            disabled={list.isLoading}
            onPageChange={page => void list.onPageChange(page)}
          />
        </div>
      </TableCard>
      <Dialog open={detailOpen} onOpenChange={setDetailOpen}>
        <DialogFrame size="md" title="実行の詳細" description="履歴と現在の状態を確認します。">
          {selected !== null && (
            <ExecutionDetail
              key={selected}
              id={selected}
              onChanged={id => {
                setSelected(id);
                void list.reload();
              }}
            />
          )}
        </DialogFrame>
      </Dialog>
    </div>
  );
}
