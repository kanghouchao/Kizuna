'use client';

import { PlusIcon, SquarePenIcon, Trash2Icon } from 'lucide-react';
import { useState } from 'react';
import { CastFieldDefinitionResponse, castFieldDefinitionApi } from '@/entities/cast';
import { useDeleteAction, useManagedList } from '@/shared/lib';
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
  // 開いた時点の写し。版は送信時に一覧の今の行から引くので、競合後に取り直した版で送り直せる
  const [editing, setEditing] = useState<CastFieldDefinitionResponse | null>(null);
  const editingNow = editing && definitions.find(row => row.id === editing.id);
  const deletion = useDeleteAction<CastFieldDefinitionResponse>({
    remove: definition => castFieldDefinitionApi.delete(definition.id, definition.version),
    successMessage: 'フィールドを削除しました',
    errorMessage: 'フィールドの削除に失敗しました',
    reload: refetch,
  });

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
        onRetry={refetch}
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
                      onClick={() => deletion.ask(definition)}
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
        onCreated={refetch}
      />
      <CastFieldEditModal
        open={editingOpen}
        definition={editing}
        version={editingNow?.version}
        onClose={() => setEditingOpen(false)}
        onReload={refetch}
      />
      <ConfirmDialog
        open={deletion.open}
        title={deletion.target ? `「${deletion.target.label}」を削除しますか？` : ''}
        description="全キャストのこのフィールドの現在の値も削除されます。同じキーで再作成しても値は復元されません。"
        onConfirm={() => void deletion.confirm()}
        onClose={deletion.cancel}
      />
    </>
  );
}
