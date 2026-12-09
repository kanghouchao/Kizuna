import { render, screen, waitFor, act, fireEvent } from '@testing-library/react';
import { advertisingApi, type Month } from '../api/advertising';
import { Dialog, DialogFrame } from '@/shared/ui';
import { CopyPreview } from './CopyPreview';
jest.mock('../api/advertising', () => ({
  ...jest.requireActual('../api/advertising'),
  advertisingApi: { month: jest.fn(), list: jest.fn() },
}));
it('明細取得後に元月の版を確認し、途中更新ならコピーを止める', async () => {
  const month = jest.mocked(advertisingApi.month);
  const list = jest.mocked(advertisingApi.list);
  let resolve!: (value: never) => void;
  month
    .mockResolvedValueOnce({ version: 1 } as Month)
    .mockResolvedValueOnce({ version: 0 } as Month)
    .mockResolvedValueOnce({ version: 2 } as Month);
  list.mockImplementationOnce(
    () =>
      new Promise(r => {
        resolve = r;
      })
  );
  render(<CopyPreview month="2026-10" disabled={false} onSubmit={jest.fn()} />);
  await waitFor(() => expect(list).toHaveBeenCalledTimes(1));
  expect(month.mock.calls).toEqual([['2026-09'], ['2026-10']]);
  await act(async () => resolve({ content: [], page: { total_pages: 1 } } as never));
  expect(
    await screen.findByText('前月が更新されたか、取得に失敗しました。先頭から再確認してください。')
  ).toBeVisible();
  expect(screen.queryByRole('button', { name: '金額を確認してコピー' })).not.toBeInTheDocument();
});
const cost = (id: string, medium: string) => ({
  id,
  store_id: 1,
  month: '2026-09',
  category: 'SALES' as const,
  medium: { id: `medium-${id}`, name: medium },
  agency_name: null,
  plan_name: null,
  inquiry_count: null,
  amount: 100,
  version: 1,
  updated_at: '2026-09-01T00:00:00Z',
});
const monthOf = (m: string, version: number, entry_count: number): Month => ({
  store_id: 1,
  month: m,
  version,
  entry_count,
  sales_amount: 0,
  recruitment_amount: 0,
  recorded_total_amount: 100 * entry_count,
  generated_at: '2026-10-01T00:00:00Z',
});
const pageOf = (rows: ReturnType<typeof cost>[], total_pages: number, number: number) =>
  ({ content: rows, page: { number, size: 20, total_pages, total_elements: 0 } }) as never;
const COPY = '金額を確認してコピー';
// 送信ボタンはダイアログの操作欄へ出る
const inDialog = (refresh?: number) => (
  <Dialog open>
    <DialogFrame size="lg" title="前月コピーの確認">
      <CopyPreview month="2026-10" refresh={refresh} disabled={false} onSubmit={jest.fn()} />
    </DialogFrame>
  </Dialog>
);
it('読み直しの指示が来たら先頭のページから読み直し、縮んだ前月の空のページで送れるようにしないこと', async () => {
  // 前月は他の操作で 2 ページから 1 ページに縮む
  let shrunk = false;
  jest
    .mocked(advertisingApi.month)
    .mockImplementation(async m =>
      m === '2026-09' ? (shrunk ? monthOf(m, 2, 1) : monthOf(m, 1, 25)) : monthOf(m, 0, 0)
    );
  const list = jest.mocked(advertisingApi.list);
  list.mockImplementation(async (_, page = 0) =>
    shrunk
      ? pageOf(page === 0 ? [cost('c', '縮んだ後の媒体')] : [], 1, page)
      : pageOf(
          [cost(page === 0 ? 'a' : 'b', page === 0 ? '一頁目の媒体' : '二頁目の媒体')],
          2,
          page
        )
  );
  const view = render(inDialog(0));
  expect(await screen.findByText('一頁目の媒体')).toBeVisible();
  fireEvent.click(screen.getByRole('button', { name: '次のページ' }));
  expect(await screen.findByText('二頁目の媒体')).toBeVisible();
  shrunk = true;
  const before = list.mock.calls.length;
  view.rerender(inDialog(1));
  expect(await screen.findByText('縮んだ後の媒体')).toBeVisible();
  expect(screen.getByText('1 / 1')).toBeVisible();
  expect(list.mock.calls.slice(before)).toEqual([['2026-09', 0]]);
  expect(screen.getByRole('button', { name: COPY })).toBeEnabled();
});
it('件数があるのに表示するページに行が無ければ、送れるようにせず先頭からの再確認を求めること', async () => {
  jest
    .mocked(advertisingApi.month)
    .mockImplementation(async m => (m === '2026-09' ? monthOf(m, 1, 1) : monthOf(m, 0, 0)));
  jest.mocked(advertisingApi.list).mockResolvedValue(pageOf([], 1, 0));
  render(inDialog());
  expect(
    await screen.findByText('前月が更新されたか、取得に失敗しました。先頭から再確認してください。')
  ).toBeVisible();
  expect(screen.queryByRole('button', { name: COPY })).not.toBeInTheDocument();
});
