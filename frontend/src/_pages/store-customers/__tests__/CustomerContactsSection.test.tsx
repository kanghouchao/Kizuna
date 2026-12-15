import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { ContactPermissionDialog } from '../ui/ContactPermissionDialog';
import { CustomerContactsSection } from '../ui/CustomerContactsSection';
import { customerApi, type ContactResponse } from '@/entities/customer';
import { useVersionedWrite } from '@/shared/lib';
import { notify } from '@/shared/notify';

jest.mock('@/entities/customer', () => ({
  customerApi: {
    contacts: jest.fn(),
    contactHistory: jest.fn(),
    addContact: jest.fn(),
    updateContact: jest.fn(),
    deleteContact: jest.fn(),
    preferContact: jest.fn(),
    unpreferContact: jest.fn(),
    setContactPermission: jest.fn(),
  },
}));
jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const pageOf = (rows: unknown[], page = 0, pageCount = 1) => ({
  rows,
  page,
  pageCount,
  total: rows.length,
});

beforeEach(() => {
  jest.clearAllMocks();
  (customerApi.contacts as jest.Mock).mockResolvedValue(pageOf([]));
  (customerApi.contactHistory as jest.Mock).mockResolvedValue(pageOf([]));
});

test('連絡先がなくても表示でき、入力して追加する', async () => {
  (customerApi.addContact as jest.Mock).mockResolvedValue({ id: 'c1' });
  render(<CustomerContactsSection customerId="customer1" />);
  expect(await screen.findByText('連絡先はありません')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '連絡先を追加' }));
  fireEvent.change(screen.getByLabelText('連絡先の値'), { target: { value: '090-1234-5678' } });
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  await waitFor(() =>
    expect(customerApi.addContact).toHaveBeenCalledWith('customer1', {
      type: 'PHONE',
      value: '090-1234-5678',
    })
  );
});

test('取得失敗を空一覧と区別し、再試行で回復する', async () => {
  (customerApi.contacts as jest.Mock).mockRejectedValueOnce(new Error('unavailable'));
  render(<CustomerContactsSection customerId="customer1" />);
  expect(await screen.findByText('連絡先を取得できませんでした')).toBeInTheDocument();
  expect(screen.queryByText('連絡先はありません')).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '再試行' }));
  expect(await screen.findByText('連絡先はありません')).toBeInTheDocument();
});

test('連絡先の再試行は、書き込みと同じく一覧と履歴をまとめて取り直す', async () => {
  (customerApi.contacts as jest.Mock).mockRejectedValueOnce(new Error('unavailable'));
  render(<CustomerContactsSection customerId="customer1" />);
  await screen.findByText('連絡先を取得できませんでした');
  await waitFor(() => expect(customerApi.contactHistory).toHaveBeenCalledTimes(1));

  fireEvent.click(screen.getByRole('button', { name: '再試行' }));

  expect(await screen.findByText('連絡先はありません')).toBeInTheDocument();
  await waitFor(() => expect(customerApi.contactHistory).toHaveBeenCalledTimes(2));
});

test('保存失敗後も入力を保持し、修正して再送できる', async () => {
  (customerApi.addContact as jest.Mock)
    .mockRejectedValueOnce(new Error('conflict'))
    .mockResolvedValue({ id: 'new' });
  render(<CustomerContactsSection customerId="customer1" />);
  await screen.findByText('連絡先はありません');
  fireEvent.click(screen.getByRole('button', { name: '連絡先を追加' }));
  fireEvent.change(screen.getByLabelText('連絡先の値'), { target: { value: 'invalid' } });
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  await waitFor(() => expect(customerApi.addContact).toHaveBeenCalled());
  expect(screen.getByLabelText('連絡先の値')).toHaveValue('invalid');
  fireEvent.change(screen.getByLabelText('連絡先の値'), { target: { value: '09012345678' } });
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  await waitFor(() =>
    expect(customerApi.addContact).toHaveBeenLastCalledWith('customer1', {
      type: 'PHONE',
      value: '09012345678',
    })
  );
});

test('優先指定を解除でき、削除は確認を経て実行し、どちらも行の版を送る', async () => {
  (customerApi.contacts as jest.Mock).mockResolvedValue(
    pageOf([{ id: 'phone1', version: 2, type: 'PHONE', value: '+819012345678', preferred: true }])
  );
  (customerApi.unpreferContact as jest.Mock).mockResolvedValue(undefined);
  (customerApi.deleteContact as jest.Mock).mockResolvedValue(undefined);
  render(<CustomerContactsSection customerId="customer1" />);
  fireEvent.click(await screen.findByRole('button', { name: '優先を解除' }));
  await waitFor(() =>
    expect(customerApi.unpreferContact).toHaveBeenCalledWith('customer1', 'phone1', 2)
  );
  await waitFor(() => expect(screen.getByRole('button', { name: '削除' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: '削除' }));
  expect(customerApi.deleteContact).not.toHaveBeenCalled();
  fireEvent.click(await screen.findByRole('button', { name: '削除する' }));
  await waitFor(() =>
    expect(customerApi.deleteContact).toHaveBeenCalledWith('customer1', 'phone1', 2)
  );
});

test('優先の付け替えの後は一覧を取り直し、外れた側の行も進んだ版で送る', async () => {
  const phone = (id: string, version: number, preferred: boolean) => ({
    id,
    version,
    type: 'PHONE',
    value: `+81901234567${id.slice(-1)}`,
    preferred,
  });
  (customerApi.contacts as jest.Mock)
    .mockResolvedValueOnce(pageOf([phone('phone1', 1, true), phone('phone2', 0, false)]))
    .mockResolvedValue(pageOf([phone('phone1', 2, false), phone('phone2', 1, true)]));
  (customerApi.preferContact as jest.Mock).mockResolvedValue(undefined);
  (customerApi.deleteContact as jest.Mock).mockResolvedValue(undefined);
  render(<CustomerContactsSection customerId="customer1" />);
  fireEvent.click(await screen.findByRole('button', { name: '優先にする' }));
  await waitFor(() =>
    expect(customerApi.preferContact).toHaveBeenCalledWith('customer1', 'phone2', 0)
  );
  await waitFor(() => expect(screen.getByRole('button', { name: '優先を解除' })).toBeEnabled());
  fireEvent.click(screen.getAllByRole('button', { name: '削除' })[0]);
  fireEvent.click(await screen.findByRole('button', { name: '削除する' }));
  await waitFor(() =>
    expect(customerApi.deleteContact).toHaveBeenCalledWith('customer1', 'phone1', 2)
  );
});

test('行の操作が版の競合で止まったら、その場で一覧を取り直して次の操作を受け付ける', async () => {
  (customerApi.contacts as jest.Mock)
    .mockResolvedValueOnce(
      pageOf([
        { id: 'phone1', version: 1, type: 'PHONE', value: '+819012345678', preferred: false },
      ])
    )
    .mockResolvedValue(
      pageOf([
        { id: 'phone1', version: 2, type: 'PHONE', value: '+819012345678', preferred: false },
      ])
    );
  (customerApi.preferContact as jest.Mock)
    .mockRejectedValueOnce({ response: { status: 412, data: {} } })
    .mockResolvedValue(undefined);
  render(<CustomerContactsSection customerId="customer1" />);
  fireEvent.click(await screen.findByRole('button', { name: '優先にする' }));
  await waitFor(() => expect(customerApi.contacts).toHaveBeenCalledTimes(2));
  expect(notify.warning).toHaveBeenCalled();
  await waitFor(() => expect(screen.getByRole('button', { name: '優先にする' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: '優先にする' }));
  await waitFor(() =>
    expect(customerApi.preferContact).toHaveBeenLastCalledWith('customer1', 'phone1', 2)
  );
});

test('行の操作の 409 は、サーバの文言を出して一覧を取り直す（別の行が変わったことを映す）', async () => {
  const message = '変更先の種類に優先連絡先があります。先に優先指定を解除してください';
  (customerApi.contacts as jest.Mock).mockResolvedValue(
    pageOf([{ id: 'phone1', version: 1, type: 'PHONE', value: '+819012345678', preferred: false }])
  );
  (customerApi.preferContact as jest.Mock).mockRejectedValueOnce({
    response: { status: 409, data: { error: message } },
  });
  render(<CustomerContactsSection customerId="customer1" />);
  fireEvent.click(await screen.findByRole('button', { name: '優先にする' }));
  await waitFor(() => expect(notify.error).toHaveBeenCalledWith(message));
  await waitFor(() => expect(customerApi.contacts).toHaveBeenCalledTimes(2));
  await waitFor(() => expect(screen.getByRole('button', { name: '優先にする' })).toBeEnabled());
});

test('編集の保存が版の競合で止まったら、入力を残したまま取り直した版で送り直せる', async () => {
  (customerApi.contacts as jest.Mock)
    .mockResolvedValueOnce(
      pageOf([
        { id: 'phone1', version: 1, type: 'PHONE', value: '+819012345678', preferred: false },
      ])
    )
    .mockResolvedValue(
      pageOf([
        { id: 'phone1', version: 3, type: 'PHONE', value: '+819099999999', preferred: false },
      ])
    );
  (customerApi.updateContact as jest.Mock)
    .mockRejectedValueOnce({ response: { status: 412, data: {} } })
    .mockResolvedValue({ id: 'phone1' });
  render(<CustomerContactsSection customerId="customer1" />);
  fireEvent.click(await screen.findByRole('button', { name: '編集' }));
  fireEvent.change(screen.getByLabelText('連絡先の値'), { target: { value: '09011112222' } });
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  await waitFor(() => expect(customerApi.contacts).toHaveBeenCalledTimes(2));
  expect(notify.warning).toHaveBeenCalled();
  expect(screen.getByLabelText('連絡先の値')).toHaveValue('09011112222');
  await waitFor(() => expect(screen.getByRole('button', { name: '保存する' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  await waitFor(() =>
    expect(customerApi.updateContact).toHaveBeenLastCalledWith(
      'customer1',
      'phone1',
      { type: 'PHONE', value: '09011112222' },
      3
    )
  );
});

test('編集中の連絡先が消えたら一覧を取り直し、保存を外して閉じられる', async () => {
  (customerApi.contacts as jest.Mock)
    .mockResolvedValueOnce(
      pageOf([{ id: 'gone', version: 0, type: 'PHONE', value: '+819012345678', preferred: false }])
    )
    .mockResolvedValue(pageOf([]));
  (customerApi.updateContact as jest.Mock).mockRejectedValue({ response: { status: 404 } });
  render(<CustomerContactsSection customerId="customer1" />);
  fireEvent.click(await screen.findByRole('button', { name: '編集' }));
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  expect(await screen.findByText('この連絡先は見つかりませんでした。')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: '保存する' })).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '閉じる' }));
  expect(await screen.findByText('連絡先はありません')).toBeInTheDocument();
});

test.each(['削除', '優先にする'])('%s が 404 なら消えた行と履歴を再取得する', async action => {
  (customerApi.contacts as jest.Mock)
    .mockResolvedValueOnce(
      pageOf([{ id: 'gone', type: 'PHONE', value: '+819012345678', preferred: false }])
    )
    .mockResolvedValue(pageOf([]));
  (customerApi.deleteContact as jest.Mock).mockRejectedValue({ response: { status: 404 } });
  (customerApi.preferContact as jest.Mock).mockRejectedValue({ response: { status: 404 } });
  render(<CustomerContactsSection customerId="customer1" />);
  fireEvent.click(await screen.findByRole('button', { name: action }));
  if (action === '削除') fireEvent.click(await screen.findByRole('button', { name: '削除する' }));
  expect(await screen.findByText('連絡先はありません')).toBeInTheDocument();
  expect(customerApi.contactHistory).toHaveBeenCalledTimes(2);
  expect(notify.warning).toHaveBeenCalled();
  expect(notify.error).not.toHaveBeenCalled();
});

test('行の許可と共同制約を区別し、根拠なしの変更を防ぐ', async () => {
  (customerApi.contacts as jest.Mock).mockResolvedValue(
    pageOf([
      {
        id: 'phone1',
        type: 'PHONE',
        value: '+819012345678',
        preferred: false,
        business_status: 'ALLOWED',
        marketing_status: 'UNKNOWN',
        effective_business_status: 'DENIED',
        effective_marketing_status: 'UNKNOWN',
      },
    ])
  );
  render(<CustomerContactsSection customerId="customer1" />);
  expect(await screen.findByText('業務連絡: 許可／共同制約: 拒否（連絡不可）')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '業務連絡の可否を変更' }));
  fireEvent.click(screen.getByRole('button', { name: '可否を保存' }));
  expect(await screen.findByText('出所を入力してください')).toBeInTheDocument();
  expect(await screen.findByText('根拠を入力してください')).toBeInTheDocument();
});

test('可否保存の失敗後に根拠を保持して再送し、全行を再取得する', async () => {
  const contact = {
    id: 'phone1',
    version: 1,
    type: 'PHONE',
    value: '+819012345678',
    preferred: false,
    business_status: 'UNKNOWN',
    marketing_status: 'UNKNOWN',
    effective_business_status: 'UNKNOWN',
    effective_marketing_status: 'UNKNOWN',
  };
  (customerApi.contacts as jest.Mock).mockResolvedValue(pageOf([contact]));
  (customerApi.setContactPermission as jest.Mock)
    .mockRejectedValueOnce(new Error('failed'))
    .mockImplementationOnce(async () => {
      (customerApi.contacts as jest.Mock).mockResolvedValue(
        pageOf([{ ...contact, business_status: 'ALLOWED', effective_business_status: 'ALLOWED' }])
      );
    });
  render(<CustomerContactsSection customerId="customer1" />);
  fireEvent.click(await screen.findByRole('button', { name: '業務連絡の可否を変更' }));
  fireEvent.click(screen.getByRole('combobox'));
  const allowed = screen.getByRole('option', { name: '許可' });
  fireEvent.pointerDown(allowed);
  fireEvent.click(allowed);
  fireEvent.change(screen.getByLabelText('出所'), { target: { value: '電話' } });
  fireEvent.change(screen.getByLabelText('根拠'), { target: { value: '本人からの回答' } });
  fireEvent.click(screen.getByRole('button', { name: '可否を保存' }));
  await waitFor(() => expect(notify.error).toHaveBeenCalled());
  expect(screen.getByLabelText('根拠')).toHaveValue('本人からの回答');
  await waitFor(() => expect(screen.getByRole('button', { name: '可否を保存' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: '可否を保存' }));
  expect(await screen.findByText('業務連絡: 許可／共同制約: 許可（連絡可）')).toBeInTheDocument();
  expect(customerApi.setContactPermission).toHaveBeenLastCalledWith(
    'customer1',
    'phone1',
    'BUSINESS',
    {
      status: 'ALLOWED',
      source: '電話',
      reason: '本人からの回答',
    },
    1
  );
});

test('可否の保存が版の競合で止まったら、根拠を残したまま取り直した版で送り直せる', async () => {
  const contact = {
    id: 'phone1',
    version: 1,
    type: 'PHONE',
    value: '+819012345678',
    preferred: false,
    business_status: 'UNKNOWN',
    marketing_status: 'UNKNOWN',
    effective_business_status: 'UNKNOWN',
    effective_marketing_status: 'UNKNOWN',
  };
  (customerApi.contacts as jest.Mock)
    .mockResolvedValueOnce(pageOf([contact]))
    .mockResolvedValue(pageOf([{ ...contact, version: 3 }]));
  (customerApi.setContactPermission as jest.Mock)
    .mockRejectedValueOnce({ response: { status: 412, data: {} } })
    .mockResolvedValue(undefined);
  render(<CustomerContactsSection customerId="customer1" />);
  fireEvent.click(await screen.findByRole('button', { name: '業務連絡の可否を変更' }));
  fireEvent.change(screen.getByLabelText('出所'), { target: { value: '電話' } });
  fireEvent.change(screen.getByLabelText('根拠'), { target: { value: '本人からの回答' } });
  fireEvent.click(screen.getByRole('button', { name: '可否を保存' }));
  await waitFor(() => expect(customerApi.contacts).toHaveBeenCalledTimes(2));
  expect(notify.warning).toHaveBeenCalled();
  expect(screen.getByLabelText('根拠')).toHaveValue('本人からの回答');
  await waitFor(() => expect(screen.getByRole('button', { name: '可否を保存' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: '可否を保存' }));
  await waitFor(() =>
    expect(customerApi.setContactPermission).toHaveBeenLastCalledWith(
      'customer1',
      'phone1',
      'BUSINESS',
      { status: 'UNKNOWN', source: '電話', reason: '本人からの回答' },
      3
    )
  );
});

test('継承履歴は新たな同意と区別し除去元と引継先を表示する', async () => {
  const state = {
    customer_id: 'customer1',
    type: 'PHONE',
    value: '+819012345678',
    preferred: false,
    deleted: false,
    business_status: 'ALLOWED',
    marketing_status: 'ALLOWED',
  };
  (customerApi.contactHistory as jest.Mock).mockResolvedValue(
    pageOf([
      {
        id: 'h1',
        contact_id: 'target',
        origin_customer_id: 'customer1',
        action: 'RESTRICTION_INHERITANCE',
        actor_id: 12,
        occurred_at: '2026-09-20T12:00:00+09:00',
        operation_id: 'operation1',
        source_contact_id: 'removed',
        before: state,
        after: { ...state, business_status: 'DENIED', marketing_status: 'UNKNOWN' },
      },
    ])
  );
  render(<CustomerContactsSection customerId="customer1" />);
  expect(await screen.findByText(/制約の継承（新たな同意ではありません）/)).toBeInTheDocument();
  expect(screen.getByText('除去元: removed／引継先: target')).toBeInTheDocument();
  expect(screen.getByText(/変更後: .*業務: 拒否／販促: 未確認/)).toBeInTheDocument();
});

test('可否の保存時に対象が消えたら一覧を取り直し、入力を閉じられる', async () => {
  (customerApi.contacts as jest.Mock)
    .mockResolvedValueOnce(
      pageOf([
        {
          id: 'gone',
          version: 0,
          type: 'PHONE',
          value: '+819012345678',
          business_status: 'UNKNOWN',
          marketing_status: 'UNKNOWN',
          effective_business_status: 'UNKNOWN',
          effective_marketing_status: 'UNKNOWN',
        },
      ])
    )
    .mockResolvedValue(pageOf([]));
  (customerApi.setContactPermission as jest.Mock).mockRejectedValue({ response: { status: 404 } });
  render(<CustomerContactsSection customerId="customer1" />);
  fireEvent.click(await screen.findByRole('button', { name: '販促連絡の可否を変更' }));
  fireEvent.change(screen.getByLabelText('出所'), { target: { value: '電話' } });
  fireEvent.change(screen.getByLabelText('根拠'), { target: { value: '本人の回答' } });
  fireEvent.click(screen.getByRole('button', { name: '可否を保存' }));
  expect(await screen.findByText('この連絡先は見つかりませんでした。')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: '可否を保存' })).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: '閉じる' }));
  expect(await screen.findByText('連絡先はありません')).toBeInTheDocument();
});

test('連絡先と履歴はそれぞれのページ送りで次のページを取り直す', async () => {
  (customerApi.contacts as jest.Mock)
    .mockResolvedValueOnce(
      pageOf([{ id: 'p1', type: 'PHONE', value: '+819011111111', preferred: false }], 0, 2)
    )
    .mockResolvedValueOnce(
      pageOf([{ id: 'p2', type: 'PHONE', value: '+819022222222', preferred: false }], 1, 2)
    );
  render(<CustomerContactsSection customerId="customer1" />);
  expect(await screen.findByText('+819011111111')).toBeInTheDocument();
  fireEvent.click(screen.getAllByRole('button', { name: '次へ' })[0]);
  expect(await screen.findByText('+819022222222')).toBeInTheDocument();
  expect(screen.queryByText('+819011111111')).not.toBeInTheDocument();
  expect(customerApi.contacts).toHaveBeenLastCalledWith('customer1', 1);
});

test('応答の前に可否のダイアログが外れても、保存の後に一覧を取り直す', async () => {
  let respond: () => void = () => {};
  (customerApi.setContactPermission as jest.Mock).mockReturnValue(
    new Promise<void>(resolve => {
      respond = resolve;
    })
  );
  const onSaved = jest.fn();
  const onClose = jest.fn();
  const contact = {
    id: 'phone1',
    version: 0,
    type: 'PHONE',
    value: '+819012345678',
    business_status: 'ALLOWED',
    marketing_status: 'UNKNOWN',
  } as ContactResponse;
  function Dialog() {
    const writer = useVersionedWrite(async () => {});
    return (
      <ContactPermissionDialog
        customerId="customer1"
        contact={contact}
        current={contact}
        listSettled
        listFailed={false}
        purpose="BUSINESS"
        open
        onClose={onClose}
        onSaved={onSaved}
        writer={writer}
      />
    );
  }
  const { unmount } = render(<Dialog />);
  fireEvent.change(screen.getByLabelText('出所'), { target: { value: '電話' } });
  fireEvent.change(screen.getByLabelText('根拠'), { target: { value: '本人からの回答' } });
  fireEvent.click(screen.getByRole('button', { name: '可否を保存' }));
  await waitFor(() => expect(customerApi.setContactPermission).toHaveBeenCalled());
  unmount();
  await act(async () => {
    respond();
  });

  expect(onSaved).toHaveBeenCalledTimes(1);
  expect(onClose).not.toHaveBeenCalled();
});

test('競合後の取り直しに失敗しても、ダイアログの中から再試行して入力を残したまま送り直せる', async () => {
  const row = { id: 'phone1', type: 'PHONE', value: '+819012345678', preferred: false };
  (customerApi.contacts as jest.Mock)
    .mockResolvedValueOnce(pageOf([{ ...row, version: 1 }]))
    .mockRejectedValueOnce(new Error('unavailable'))
    .mockResolvedValue(pageOf([{ ...row, version: 3 }]));
  (customerApi.updateContact as jest.Mock)
    .mockRejectedValueOnce({ response: { status: 412, data: {} } })
    .mockResolvedValue({ id: 'phone1' });
  render(<CustomerContactsSection customerId="customer1" />);
  fireEvent.click(await screen.findByRole('button', { name: '編集' }));
  fireEvent.change(screen.getByLabelText('連絡先の値'), { target: { value: '09011112222' } });
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));

  const dialog = await screen.findByRole('dialog');
  fireEvent.click(await within(dialog).findByRole('button', { name: '再試行' }));

  await waitFor(() => expect(screen.getByRole('button', { name: '保存する' })).toBeEnabled());
  expect(screen.getByLabelText('連絡先の値')).toHaveValue('09011112222');
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));
  await waitFor(() =>
    expect(customerApi.updateContact).toHaveBeenLastCalledWith(
      'customer1',
      'phone1',
      { type: 'PHONE', value: '09011112222' },
      3
    )
  );
});

test('保存の後の取り直しが終わるまで、古い版を持つ行の操作を塞ぐ', async () => {
  const row = { id: 'phone1', type: 'PHONE', value: '+819012345678', preferred: false };
  let respond: (page: unknown) => void = () => {};
  (customerApi.contacts as jest.Mock)
    .mockResolvedValueOnce(pageOf([{ ...row, version: 1 }]))
    .mockReturnValueOnce(
      new Promise(resolve => {
        respond = resolve;
      })
    );
  (customerApi.updateContact as jest.Mock).mockResolvedValue({ id: 'phone1' });
  render(<CustomerContactsSection customerId="customer1" />);
  fireEvent.click(await screen.findByRole('button', { name: '編集' }));
  fireEvent.change(screen.getByLabelText('連絡先の値'), { target: { value: '09011112222' } });
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));

  await waitFor(() => expect(customerApi.contacts).toHaveBeenCalledTimes(2));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(screen.getByRole('button', { name: '削除' })).toBeDisabled();

  await act(async () => {
    respond(pageOf([{ ...row, version: 2 }]));
  });
  await waitFor(() => expect(screen.getByRole('button', { name: '削除' })).toBeEnabled());
});
