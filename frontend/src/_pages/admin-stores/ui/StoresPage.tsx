'use client';

import { useState } from 'react';
import { ExternalLinkIcon, PlusIcon, SquarePenIcon, StoreIcon, Trash2Icon } from 'lucide-react';
import { useRouter } from 'next/navigation';
import { Store, isStoreDomain, adminStoreApi } from '@/entities/store';
import { useStoreContext } from '@/entities/user';
import { useDeleteAction, useListPage } from '@/shared/lib';
import { ListPage } from '@/widgets/list-page';
import {
  Badge,
  Button,
  ConfirmDialog,
  Input,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/shared/ui';

/** 一覧 1 ページあたりの件数 */
const PAGE_SIZE = 10;

export default function StoresPage() {
  const router = useRouter();
  const { reload: reloadStores } = useStoreContext();
  const [searchTerm, setSearchTerm] = useState('');
  const list = useListPage<Store, string>(
    (page, search) =>
      adminStoreApi.getList({
        page,
        size: PAGE_SIZE,
        search: search || undefined,
      }),
    ''
  );
  const stores = list.rows;

  // 一覧の行の版で消す。版が古ければ 412 で一覧を取り直し、取り直した版で消し直せる
  const deletion = useDeleteAction<Store>({
    // 共有の店舗一覧は、削除が失敗しても古いことがある（404 は既に消えた店舗）。成否を問わず要求の中で取り直す
    remove: async store => {
      try {
        await adminStoreApi.delete(store.id, store.version);
      } finally {
        void reloadStores();
      }
    },
    successMessage: '店舗を削除しました',
    errorMessage: '店舗の削除に失敗しました',
    reload: list.reload,
  });

  return (
    <>
      <ListPage
        title="店舗一覧"
        description="システム内の全ての店舗を管理します"
        actions={
          <Button onClick={() => router.push('/admin/stores/create')}>
            <PlusIcon />
            店舗を追加
          </Button>
        }
        search={{
          onSearch: () => void list.search(searchTerm),
          content: (
            <>
              <div className="w-full md:max-w-xs">
                <label htmlFor="search" className="sr-only">
                  店舗を検索
                </label>
                <Input
                  type="text"
                  name="search"
                  id="search"
                  value={searchTerm}
                  onChange={e => setSearchTerm(e.target.value)}
                  placeholder="店舗名またはドメインで検索..."
                />
              </div>
              <Button type="submit">検索</Button>
              {searchTerm && (
                <Button
                  type="button"
                  variant="outline"
                  onClick={() => {
                    setSearchTerm('');
                    void list.search('');
                  }}
                >
                  クリア
                </Button>
              )}
            </>
          ),
        }}
        state={list}
        emptyMessage={
          <>
            <StoreIcon className="mx-auto h-12 w-12 text-muted-foreground" />
            <h3 className="mt-2 text-sm font-medium text-foreground">店舗がありません</h3>
            <p className="mt-1 text-sm text-muted-foreground">
              {searchTerm ? '該当する店舗が見つかりません' : '最初の店舗を作成しましょう'}
            </p>
            <div className="mt-6">
              <Button onClick={() => router.push('/admin/stores/create')}>
                <PlusIcon />
                店舗を追加
              </Button>
            </div>
          </>
        }
        errorMessage="店舗一覧の読み込みに失敗しました"
        onRetry={list.reload}
      >
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>店舗名</TableHead>
              <TableHead>ドメイン</TableHead>
              <TableHead>稼働状態</TableHead>
              <TableHead>登録日</TableHead>
              <TableHead className="text-right">アクション</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {stores.map(store => (
              <TableRow key={store.id}>
                <TableCell className="font-medium text-foreground">{store.name}</TableCell>
                <TableCell>
                  {/* 店舗サイトは店舗ドメインの別ホストで配信されるため、
                      現在のスキームを引き継ぐプロトコル相対 URL で別タブへ開く。
                      ホスト名の形でない値はリンクにしない（`正規.example@攻撃者.example` の
                      ような行は前半が userinfo と解釈され、別ホストへの導線になる） */}
                  {isStoreDomain(store.domain ?? '') ? (
                    <a
                      href={`//${store.domain}`}
                      target="_blank"
                      rel="noopener noreferrer"
                      className="inline-flex items-center gap-1 text-primary-strong hover:underline"
                    >
                      {store.domain}
                      <ExternalLinkIcon className="h-3.5 w-3.5" />
                    </a>
                  ) : (
                    <span className="text-muted-foreground">{store.domain}</span>
                  )}
                </TableCell>
                <TableCell>
                  {/* 準備中は素の outline、稼働中は肯定側の tint（DESIGN.md のステータスピル） */}
                  {store.status === 'PREPARING' && <Badge variant="outline">準備中</Badge>}
                  {store.status === 'ACTIVE' && (
                    <Badge
                      variant="outline"
                      className="border-transparent bg-success/10 text-success-strong"
                    >
                      稼働中
                    </Badge>
                  )}
                </TableCell>
                <TableCell className="text-muted-foreground">
                  {store.created_at ? new Date(store.created_at).toLocaleDateString('ja-JP') : ''}
                </TableCell>
                <TableCell className="text-right">
                  <div className="flex justify-end gap-1">
                    <Button
                      variant="ghost"
                      size="icon-sm"
                      aria-label="編集"
                      onClick={() => router.push(`/admin/stores/${store.id}/edit`)}
                    >
                      <SquarePenIcon />
                    </Button>
                    {/* 稼働を始めた店舗は消せない。押せば必ず断られる導線は出さない */}
                    {store.status === 'PREPARING' && (
                      <Button
                        variant="ghost"
                        size="icon-sm"
                        aria-label="削除"
                        onClick={() => deletion.ask(store)}
                      >
                        <Trash2Icon />
                      </Button>
                    )}
                  </div>
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </ListPage>

      {/* ダイアログは一覧の loading / empty に連動して消えないよう外殻の外に置く */}
      <ConfirmDialog
        open={deletion.open}
        title={deletion.target ? `店舗「${deletion.target.name}」を削除しますか？` : ''}
        description="この操作は取り消せません。"
        onConfirm={() => void deletion.confirm()}
        onClose={deletion.cancel}
      />
    </>
  );
}
