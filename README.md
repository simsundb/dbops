# 资源管控中心 · dbops

面向 Oracle / GaussDB / MySQL 的数据库运维桌面工具（Java 21 + Swing + FlatLaf）。

## 功能

- 数据源管理（Oracle / GaussDB / MySQL）
- GaussDB 表结构对比
- 跨平台数据同步：Oracle→GaussDB、MySQL→GaussDB、GaussDB→Oracle、Excel/CSV→Oracle/GaussDB（可一次导入多个文件）
- SQL 脚本执行（断点续跑）
- GaussDB 巡检、对象查询、自定义查询、SSH 备份
- 数据质量规则配置 / 生成脚本 / 批量执行
- 首页与「功能」菜单的显示项可在「文件 → 设置」中勾选（默认隐藏 对象查询 / 自定义查询 / 数据质量）

## 快速开始

### 用可执行包（推荐，无需安装 Java）

- **macOS**：`dist/DBOps-1.0.dmg`，拖入「应用程序」即可；首次打开如被拦截，右键 → 打开。
- **Windows**：`dist\app-windows\DBOps\DBOps.exe`（或 MSI 安装包）。

### 从源码运行

需要 JDK 21：

```bash
mvn clean package
java -jar target/db-project-1.0-SNAPSHOT.jar   # 在项目根目录执行，配置从 ./conf 读取
```

## 打包

```bash
# macOS
bash packaging/package-macos.sh
# Windows（必须在 Windows 上执行）
powershell -ExecutionPolicy Bypass -File packaging\package-windows.ps1
```

产物自带 JRE，并会把当前 `conf/`（含数据源）一起打包。`jpackage` 不支持跨平台构建，Windows 包也可用 GitHub Actions 的 `package` 工作流生成。

## 文档

- [操作手册（新手上手指南 + 手工打包步骤）](docs/操作手册.md)

## 测试

```bash
mvn test
```
