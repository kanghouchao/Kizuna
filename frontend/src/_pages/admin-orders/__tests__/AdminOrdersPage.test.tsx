import { fireEvent, render, screen } from '@testing-library/react';
import AdminOrdersPage from '../ui/AdminOrdersPage';
import { orderApi, type AdminOrder } from '@/entities/order';
import { useMe } from '@/entities/user';
import type { PermissionCode } from '@/entities/user';

jest.mock('@/widgets/admin-shell', () => ({
  DeniedPage: () => <p role="alert">権限の無い画面</p>,
}));

jest.mock('@/entities/user/model/MeContext', () => ({
  ...jest.requireActual('@/entities/user/model/MeContext'),
  useMe: jest.fn(),
}));
// 横断一覧は店舗の画面ではないので、URL の店舗は定まらない。
jest.mock('@/entities/user', () => ({
  ...jest.requireActual('@/entities/user'),
  useStoreContext: () => ({ currentStoreId: undefined }),
}));
jest.mock('@/entities/order', () => ({
  ...jest.requireActual('@/entities/order'),
  orderApi: { adminList: jest.fn(), correctionHistory: jest.fn() },
}));
const mockedUseMe = useMe as jest.MockedFunction<typeof useMe>;
const meWith = (permissions: PermissionCode[]) =>
  mockedUseMe.mockReturnValue({
    me: {
      email: 'staff@example.com',
      user_type: 'STAFF',
      permissions,
      line_linked: false,
      email_verified: false,
      version: 0,
    },
    isLoading: false,
    failure: null,
    reload: jest.fn(),
    setMe: jest.fn(),
  });
const row: AdminOrder = {
  completion_invalidated: false,
  id: 'o1',
  store_id: 2,
  status: 'COMPLETED',
  business_date: '2026-09-14',
  completed_at: '2026-09-15T01:00:00Z',
  accrued_remuneration: 7000,
  total_remuneration: 7000,
  total_fee: 11900,
  course: {
    service_id: 's1',
    revision_id: 'r1',
    revision_number: 1,
    name: '標準',
    duration_minutes: 60,
    price: 12000,
    remuneration: 7000,
    adoption_basis: 'CURRENT_SETTING',
    adopted_at: '2026-09-14T00:00:00Z',
  },
};
beforeEach(() => {
  jest.clearAllMocks();
  meWith(['ORDER_SET_VIEW', 'OPERATIONAL_REPORT_SET_VIEW']);
});
it('店舗の受注の権限も持つ参照者は行の店舗で履歴を開き、訂正操作は表示しない', async () => {
  meWith(['ORDER_SET_VIEW', 'ORDER_MANAGE']);
  jest.mocked(orderApi.adminList).mockResolvedValue({
    rows: [row],
    total: 1,
    page: 0,
    pageCount: 1,
  });
  jest
    .mocked(orderApi.correctionHistory)
    .mockResolvedValue({ rows: [], page: 0, pageCount: 1, total: 0 });
  render(<AdminOrdersPage />);
  expect(await screen.findByRole('table', { name: '受注一覧' })).toBeInTheDocument();
  expect(screen.getByText('¥7,000')).toBeInTheDocument();
  expect(screen.getByText('¥11,900')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /詳細.*受注 o1/ }));
  expect(screen.getByRole('dialog')).toHaveTextContent('原完了日時');
  const detailDialog = screen.getByRole('dialog');
  fireEvent.click(screen.getByRole('button', { name: 'Close' }));
  expect(detailDialog).toHaveTextContent('原完了日時');
  fireEvent.click(screen.getByRole('button', { name: /訂正履歴.*受注 o1/ }));
  expect(await screen.findByText('訂正履歴はありません')).toBeInTheDocument();
  expect(orderApi.correctionHistory).toHaveBeenCalledWith('o1', 0, 2);
  expect(screen.queryByRole('button', { name: '訂正する' })).not.toBeInTheDocument();
});
it('権限のない利用者には一覧を取得せず拒否を示す', async () => {
  meWith([]);
  render(<AdminOrdersPage />);
  expect(await screen.findByRole('alert')).toHaveTextContent('権限の無い画面');
  expect(orderApi.adminList).not.toHaveBeenCalled();
});

it('帳票閲覧権限のない注文参照者には帳票入口を表示しない', async () => {
  meWith(['ORDER_SET_VIEW']);
  jest.mocked(orderApi.adminList).mockResolvedValue({ rows: [], total: 0, page: 0, pageCount: 0 });
  render(<AdminOrdersPage />);
  await screen.findByText('受注はありません。');
  expect(screen.queryByRole('link', { name: '運営金額集計' })).not.toBeInTheDocument();
});

it('店舗集合を跨ぐ照会の権限だけでは店舗級の訂正履歴への入口を出さない', async () => {
  jest.mocked(orderApi.adminList).mockResolvedValue({
    rows: [row],
    total: 1,
    page: 0,
    pageCount: 1,
  });
  render(<AdminOrdersPage />);
  expect(await screen.findByRole('button', { name: /詳細.*受注 o1/ })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /訂正履歴/ })).not.toBeInTheDocument();
  expect(screen.getByRole('link', { name: '運営金額集計' })).toBeInTheDocument();
});
