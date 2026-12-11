import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { useState } from 'react';
import { CastEnrollmentPanel } from '../ui/CastEnrollmentPanel';
import { castApi, type CastResponse } from '@/entities/cast';
import { useVersionedWrite } from '@/shared/lib';

jest.mock('@/entities/cast', () => ({
  ...jest.requireActual('@/entities/cast'),
  castApi: {
    suspend: jest.fn(),
    resume: jest.fn(),
    withdraw: jest.fn(),
    statusHistories: jest.fn(),
    snapshots: jest.fn(),
  },
}));
const api = jest.mocked(castApi);

/** 編集画面と同じく、応答を在籍へ反映して次の操作に新しい版を渡す。 */
function Panel({ initial }: { initial: CastResponse }) {
  const [cast, setCast] = useState(initial);
  const writer = useVersionedWrite(async () => {});
  return (
    <CastEnrollmentPanel
      cast={cast}
      writer={writer}
      onPress={jest.fn()}
      conflictNotice={null}
      onChanged={result => setCast(current => ({ ...current, ...result }))}
    />
  );
}

beforeEach(() => {
  jest.clearAllMocks();
  api.statusHistories.mockResolvedValue({ rows: [], page: 0, pageCount: 0, total: 0 });
  api.snapshots.mockResolvedValue({ rows: [], page: 0, pageCount: 0, total: 0 });
});

it('退店は確認後だけ実行し、完了後は状態操作を表示しない', async () => {
  api.withdraw.mockResolvedValue({
    id: 'e1',
    status: 'WITHDRAWN',
    ended_at: '2026-09-10T12:00:00+09:00',
    version: 2,
  });
  render(
    <Panel initial={{ id: 'e1', status: 'ENROLLED', started_on: '2026-04-01', version: 1 }} />
  );
  expect(screen.getByText('入店日: 2026-04-01')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '退店する' }));
  let dialog = screen.getByRole('alertdialog');
  expect(within(dialog).getByText(/元に戻せません/)).toBeInTheDocument();
  fireEvent.click(within(dialog).getByRole('button', { name: 'キャンセル' }));
  expect(api.withdraw).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole('button', { name: '退店する' }));
  dialog = screen.getByRole('alertdialog');
  fireEvent.click(within(dialog).getByRole('button', { name: '退店する' }));
  await waitFor(() =>
    expect(screen.queryByRole('button', { name: '退店する' })).not.toBeInTheDocument()
  );
  expect(screen.getByText('在籍状態: 退店')).toBeInTheDocument();
  expect(api.withdraw).toHaveBeenCalledWith('e1', 1);
});

it('停止の後の再開は停止の応答の版で送ること', async () => {
  api.suspend.mockResolvedValue({ id: 'e1', status: 'SUSPENDED', version: 4 });
  api.resume.mockResolvedValue({ id: 'e1', status: 'ENROLLED', version: 5 });
  render(<Panel initial={{ id: 'e1', status: 'ENROLLED', version: 3 }} />);
  fireEvent.click(screen.getByRole('button', { name: '停止する' }));
  fireEvent.click(await screen.findByRole('button', { name: '再開する' }));
  await screen.findByRole('button', { name: '停止する' });
  expect(api.suspend).toHaveBeenCalledWith('e1', 3);
  expect(api.resume).toHaveBeenCalledWith('e1', 4);
});

it('履歴をページ送りで取り直し、失敗時はその領域から再試行できる', async () => {
  api.statusHistories
    .mockResolvedValueOnce({
      rows: [
        {
          id: 'h2',
          previous_status: 'ENROLLED',
          new_status: 'SUSPENDED',
          actor_id: 7,
          recorded_at: '2026-09-10T12:00:00Z',
        },
      ],
      page: 0,
      pageCount: 2,
      total: 2,
    })
    .mockResolvedValueOnce({
      rows: [
        { id: 'h1', new_status: 'ENROLLED', actor_id: 7, recorded_at: '2026-09-09T12:00:00Z' },
      ],
      page: 1,
      pageCount: 2,
      total: 2,
    });
  api.snapshots.mockRejectedValueOnce(new Error('network')).mockResolvedValueOnce({
    rows: [
      {
        id: 's1',
        actor_id: 7,
        recorded_at: '2026-09-09T12:00:00Z',
        custom_fields: { deleted_key: '変更前' },
      },
    ],
    page: 0,
    pageCount: 1,
    total: 1,
  });
  render(<Panel initial={{ id: 'e1', status: 'SUSPENDED', version: 0 }} />);
  fireEvent.click(screen.getByRole('heading', { name: '在籍履歴', level: 2 }).closest('summary')!);
  fireEvent.click(
    screen.getByRole('heading', { name: '内部情報の編集履歴', level: 2 }).closest('summary')!
  );
  const historyRegion = screen.getByRole('region', { name: '在籍履歴' });
  fireEvent.click((await within(historyRegion).findAllByRole('button', { name: '次へ' }))[0]);
  expect(await screen.findByText('入店（在籍中）')).toBeInTheDocument();
  expect(screen.queryByText('在籍中 → 在籍停止')).not.toBeInTheDocument();
  expect(api.statusHistories).toHaveBeenLastCalledWith('e1', 1);
  fireEvent.click(
    within(screen.getByRole('region', { name: '内部情報の編集履歴' })).getByRole('button', {
      name: '再試行',
    })
  );
  expect(await screen.findByText('deleted_key')).toBeInTheDocument();
  expect(screen.getByText('変更前')).toBeInTheDocument();
});

it('履歴は初期状態で折り畳み、開くと読める', async () => {
  render(<Panel initial={{ id: 'e1', status: 'ENROLLED', version: 0 }} />);
  const summary = screen.getByRole('heading', { name: '在籍履歴', level: 2 }).closest('summary')!;
  expect(summary.closest('details')).not.toHaveAttribute('open');
  expect(
    screen.getByRole('heading', { name: '内部情報の編集履歴', level: 2 }).closest('details')
  ).not.toHaveAttribute('open');
  fireEvent.click(summary);
  expect(await screen.findByText('在籍履歴はありません')).toBeVisible();
});
