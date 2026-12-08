-- 企业创建预留的非敏感输入冻结；在原公共表版本之后按Flyway顺序执行。
-- 只增加两列，保留全部原行、身份、状态及能力字段；历史NULL行不得自动补成新命令。
-- 新建预留由应用同时写入十三字段快照和独立请求摘要；组件实际来源仍须另按来源合同冻结。
-- 重复执行由Flyway历史控制，不用IF NOT EXISTS掩盖未知结构；失败保全现场，沿原安装恢复窗口处理。
-- 回退须恢复对应版本的备份和应用，不自动删列或覆盖既有命令；本文件不授权执行。
ALTER TABLE tenant_creation_reservation
    ADD COLUMN request_sha256 CHAR(64) NULL COMMENT '十三字段实际创建输入的SHA256；历史NULL表示未冻结，不自动回填',
    ADD COLUMN command_snapshot_json JSON NULL COMMENT '版本1非敏感创建输入及摘要快照；不代替组件来源或授权证明';
