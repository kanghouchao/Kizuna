'use client';

import { PlusIcon, SquarePenIcon, Trash2Icon } from 'lucide-react';
import { useState } from 'react';
import { CastFieldDefinitionResponse, castFieldDefinitionApi } from '@/entities/cast';
import { useManagedList, useVersionedWrite } from '@/shared/lib';
import { notify } from '@/shared/notify';
import { ListPage } from '@/widgets/list-page';
import {
  Badge,
  Button,
  ConfirmDialog,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/shared/ui';
import { CastFieldCreateModal } from './CastFieldCreateModal';
import { CastFieldEditModal } from './CastFieldEditModal';

/** キャストのカスタムフィールド定義管理ページ。 */
export default function CastFieldsPage() {
  const {
    items: definitions,
    isLoading,
    failed,
    refetch,
  } = useManagedList<CastFieldDefinitionResponse>(() => castFieldDefinitionApi.list());
  const [createOpen, setCreateOpen] = useState(false);
  const [editingOpen, setEditingOpen] = useState(false);
  const [editing, setEditing] = useState<CastFieldDefinitionResponse | null>(null);
  const [deletingOpen, setDeletingOpen] = useState(false);
  const [deleting, setDeleting] = useState<CastFieldDefinitionResponse | null>(null);
  // 編集と削除は同じ定義の版を送るので、一つの書き込みが送信中と競合を受け持つ
  const writer = useVersionedWrite(refetch);
  const locked = writer.busy || writer.conflict;

  /**
   * 確認を経た削除。版は確認が名乗った行のもの。一覧の行には失われる入力が無いので、
   * 競合はその場で取り直す。
   */
  const remove = async (target: CastFieldDefinitionResponse) => {
    const outcome = await writer.write(
      () => castFieldDefinitionApi.delete(target.id, target.version),
      {
        success: 'フィールドを削除しました',
        failure: 'フィールドの削除に失敗しました',
        onSuccess: () => void writer.reload(),
      }
    );
    if (outcome === 'conflict') await writer.reload();
    // 確認ダイアログは押した時点で閉じるので、送らなかったことを黙って捨てない
    else if (outcome === 'refused')
      notify.error('前の操作が終わってから、もう一度実行してください');
  };

  return (
    <>
      <ListPage
        title="カスタムフィールド管理"
        description="キャストの追加プロフィール項目を定義します。公開設定した項目は公開詳細ページに表示されます。"
        actions={
          <Button onClick={() => setCreateOpen(true)}>
            <PlusIcon />
            フィールドを追加
          </Button>
        }
        state={{ rows: definitions, isLoading, failed }}
        emptyMessage="フィールドが登録されていません"
        errorMessage="フィールド定義一覧の取得に失敗しました"
        onRetry={() => void writer.reload()}
      >
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>key</TableHead>
              <TableHead>label</TableHead>
              <TableHead>公開設定</TableHead>
              <TableHead>表示順</TableHead>
              <TableHead className="text-right">アクション</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {definitions.map(definition => (
              <TableRow key={definition.id}>
                <TableCell className="font-medium text-foreground">{definition.key}</TableCell>
                <TableCell className="text-muted-foreground">{definition.label}</TableCell>
                <TableCell>
                  {definition.is_public ? (
                    <Badge
                      variant="outline"
                      className="border-transparent bg-success/10 text-success-strong"
                    >
                      公開
                    </Badge>
                  ) : (
                    <Badge
                      variant="outline"
                      className="border-transparent bg-muted text-foreground"
                    >
                      非公開
                    </Badge>
                  )}
                </TableCell>
                <TableCell className="text-muted-foreground">{definition.display_order}</TableCell>
                <TableCell className="text-right">
                  <div className="flex justify-end gap-1">
                    <Button
                      variant="ghost"
                      size="icon-sm"
                      aria-label="編集"
                      disabled={locked}
                      onClick={() => {
                        setEditing(definition);
                        setEditingOpen(true);
                      }}
                    >
                      <SquarePenIcon />
                    </Button>
                    <Button
                      variant="ghost"
                      size="icon-sm"
                      aria-label="削除"
                      disabled={locked}
                      onClick={() => {
                        setDeleting(definition);
                        setDeletingOpen(true);
                      }}
                    >
                      <Trash2Icon />
                    </Button>
                  </div>
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </ListPage>

      {/* モーダル・ダイアログは一覧の loading / empty に連動して消えないよう外殻の外に置く */}
      <CastFieldCreateModal
        open={createOpen}
        onClose={() => setCreateOpen(false)}
        onCreated={() => void writer.reload()}
      />
      <CastFieldEditModal
        open={editingOpen}
        definition={editing}
        writer={writer}
        onClose={() => setEditingOpen(false)}
      />
      <ConfirmDialog
        open={deletingOpen}
        title={deleting ? `「${deleting.label}」を削除しますか？` : ''}
        description="全キャストのこのフィールドの現在の値も削除されます。同じキーで再作成しても値は復元されません。"
        onConfirm={() => deleting !== null && void remove(deleting)}
        onClose={() => setDeletingOpen(false)}
      />
    </>
  );
}
