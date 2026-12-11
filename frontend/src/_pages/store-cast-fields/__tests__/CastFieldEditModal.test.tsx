import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { notify } from '@/shared/notify';
import type { CastFieldDefinitionResponse } from '@/entities/cast';
import { castFieldDefinitionApi } from '@/entities/cast';
import { CastFieldEditModal } from '../ui/CastFieldEditModal';

jest.mock('@/entities/cast', () => ({
  castFieldDefinitionApi: { update: jest.fn() },
}));

jest.mock('@/shared/notify', () => ({
  notify: { success: jest.fn(), error: jest.fn(), warning: jest.fn() },
}));

const mockedApi = castFieldDefinitionApi as jest.Mocked<typeof castFieldDefinitionApi>;

const definition = (
  override: Partial<CastFieldDefinitionResponse> = {}
): CastFieldDefinitionResponse =>
  ({
    id: 'def-1',
    key: 'blood_type',
    label: '血液型',
    display_order: 3,
    is_public: false,
    version: 5,
    ...override,
  }) as CastFieldDefinitionResponse;

describe('カスタムフィールド定義の編集モーダル', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockedApi.update.mockResolvedValue({} as never);
  });

  it('編集対象が null なら開いていても描画しない', () => {
    render(
      <CastFieldEditModal
        open
        definition={null}
        onClose={jest.fn()}
        version={5}
        onReload={jest.fn()}
      />
    );

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('key は編集できず表示のみとする', () => {
    render(
      <CastFieldEditModal
        open
        definition={definition()}
        onClose={jest.fn()}
        version={5}
        onReload={jest.fn()}
      />
    );

    expect(screen.getByText('blood_type')).toBeInTheDocument();
    expect(screen.queryByLabelText('key')).not.toBeInTheDocument();
  });

  it('既存値がフォームへ初期表示される', () => {
    render(
      <CastFieldEditModal
        open
        definition={definition()}
        onClose={jest.fn()}
        version={5}
        onReload={jest.fn()}
      />
    );

    expect(screen.getByLabelText('label')).toHaveValue('血液型');
    expect(screen.getByLabelText('表示順')).toHaveValue(3);
  });

  it('表示順は数値型のまま更新 API へ送られる', async () => {
    render(
      <CastFieldEditModal
        open
        definition={definition()}
        onClose={jest.fn()}
        version={5}
        onReload={jest.fn()}
      />
    );

    fireEvent.change(screen.getByLabelText('表示順'), { target: { value: '12' } });
    fireEvent.click(screen.getByRole('button', { name: '保存する' }));

    await waitFor(() => expect(mockedApi.update).toHaveBeenCalledTimes(1));
    expect(mockedApi.update.mock.calls[0][0]).toBe('def-1');
    expect(mockedApi.update.mock.calls[0][2]).toBe(5);
    const body = mockedApi.update.mock.calls[0][1];
    expect(body).toEqual({ label: '血液型', display_order: 12 });
    expect(typeof body.display_order).toBe('number');
  });

  it('公開チェックは真偽値で送られる', async () => {
    render(
      <CastFieldEditModal
        open
        definition={definition()}
        onClose={jest.fn()}
        version={5}
        onReload={jest.fn()}
      />
    );

    expect(screen.queryByRole('checkbox')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '保存する' }));

    await waitFor(() => expect(mockedApi.update).toHaveBeenCalledTimes(1));
    const body = mockedApi.update.mock.calls[0][1];
    expect(body).not.toHaveProperty('is_public');
  });

  it('label が空なら文言を欄の傍に出し、更新 API を呼ばない', async () => {
    render(
      <CastFieldEditModal
        open
        definition={definition()}
        onClose={jest.fn()}
        version={5}
        onReload={jest.fn()}
      />
    );

    fireEvent.change(screen.getByLabelText('label'), { target: { value: '' } });
    fireEvent.click(screen.getByRole('button', { name: '保存する' }));

    const message = await screen.findByText('label を入力してください');
    expect(screen.getByLabelText('label')).toHaveAttribute(
      'aria-describedby',
      expect.stringContaining(message.id)
    );
    expect(mockedApi.update).not.toHaveBeenCalled();
  });

  // 空欄の数値入力は NaN であって null でも空文字でもないため required 単独では素通りし、
  // display_order: null が送信されてしまう。文言を出せているのは validate の側。
  it('表示順が空なら文言を出し、display_order を欠いたまま送らないこと', async () => {
    render(
      <CastFieldEditModal
        open
        definition={definition()}
        onClose={jest.fn()}
        version={5}
        onReload={jest.fn()}
      />
    );

    fireEvent.change(screen.getByLabelText('表示順'), { target: { value: '' } });
    fireEvent.click(screen.getByRole('button', { name: '保存する' }));

    expect(await screen.findByText('表示順を入力してください')).toBeInTheDocument();
    expect(mockedApi.update).not.toHaveBeenCalled();
  });

  it('更新成功で一覧を取り直して閉じる', async () => {
    const onClose = jest.fn();
    const onUpdated = jest.fn();
    render(
      <CastFieldEditModal
        open
        definition={definition()}
        onClose={onClose}
        version={5}
        onReload={onUpdated}
      />
    );

    fireEvent.click(screen.getByRole('button', { name: '保存する' }));

    await waitFor(() => expect(onUpdated).toHaveBeenCalledTimes(1));
    expect(notify.success).toHaveBeenCalledWith('フィールドを更新しました');
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('キャンセルは更新せず閉じる', () => {
    const onClose = jest.fn();
    render(
      <CastFieldEditModal
        open
        definition={definition()}
        onClose={onClose}
        version={5}
        onReload={jest.fn()}
      />
    );

    fireEvent.click(screen.getByRole('button', { name: 'キャンセル' }));

    expect(onClose).toHaveBeenCalledTimes(1);
    expect(mockedApi.update).not.toHaveBeenCalled();
  });

  // noValidate は type="number" の暗黙の step=1 まで止める。引き継ぎが無いと 1.5 が
  // Integer の displayOrder へ届き、欄の傍ではなくサーバから返ってくる。
  it('表示順に小数を入れると文言を出して更新を呼ばないこと', async () => {
    render(
      <CastFieldEditModal
        open
        definition={definition()}
        onClose={jest.fn()}
        version={5}
        onReload={jest.fn()}
      />
    );

    fireEvent.change(screen.getByLabelText('表示順'), { target: { value: '1.5' } });
    fireEvent.click(screen.getByRole('button', { name: '保存する' }));

    expect(await screen.findByText('表示順は整数で入力してください')).toBeInTheDocument();
    expect(mockedApi.update).not.toHaveBeenCalled();
  });
});

it('公開区分の変更は削除と再作成を案内し、保存せず一覧へ戻れる', () => {
  const onClose = jest.fn();
  render(
    <CastFieldEditModal
      open
      definition={definition()}
      onClose={onClose}
      version={5}
      onReload={jest.fn()}
    />
  );
  expect(screen.getByText(/削除してから新しく作成/)).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'フィールド一覧へ戻る' }));
  expect(onClose).toHaveBeenCalled();
});

it('版の競合では入力を残したまま一覧を取り直し、取り直した版で送り直せる', async () => {
  mockedApi.update
    .mockRejectedValueOnce({
      response: {
        status: 412,
        data: { error: 'カスタムフィールド定義が他の操作で更新されています' },
      },
    })
    .mockResolvedValueOnce({} as never);
  const onReload = jest.fn().mockResolvedValue(undefined);
  // 開いた時点の写しは取り直しても変わらない。版だけが一覧の今の行から来る
  const target = definition();
  const { rerender } = render(
    <CastFieldEditModal
      open
      definition={target}
      version={5}
      onClose={jest.fn()}
      onReload={onReload}
    />
  );

  fireEvent.change(screen.getByLabelText('label'), { target: { value: '入力中の名前' } });
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));

  await waitFor(() => expect(onReload).toHaveBeenCalledTimes(1));
  expect(notify.warning).toHaveBeenCalledWith('カスタムフィールド定義が他の操作で更新されています');
  expect(screen.getByLabelText('label')).toHaveValue('入力中の名前');

  rerender(
    <CastFieldEditModal
      open
      definition={target}
      version={6}
      onClose={jest.fn()}
      onReload={onReload}
    />
  );
  await waitFor(() => expect(screen.getByRole('button', { name: '保存する' })).toBeEnabled());
  expect(screen.getByLabelText('label')).toHaveValue('入力中の名前');
  fireEvent.click(screen.getByRole('button', { name: '保存する' }));

  await waitFor(() => expect(mockedApi.update).toHaveBeenCalledTimes(2));
  expect(mockedApi.update).toHaveBeenLastCalledWith(
    'def-1',
    { label: '入力中の名前', display_order: 3 },
    6
  );
});

it('一覧に行が無ければ送らせず、その旨を出す', () => {
  render(
    <CastFieldEditModal
      open
      definition={definition()}
      version={undefined}
      onClose={jest.fn()}
      onReload={jest.fn()}
    />
  );
  expect(screen.getByRole('alert')).toHaveTextContent('一覧に見つかりません');
  expect(screen.getByRole('button', { name: '保存する' })).toBeDisabled();
});
