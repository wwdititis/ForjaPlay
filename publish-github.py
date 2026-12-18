#!/usr/bin/env python3
"""Publish a verified Forja Play local release to its private GitHub repository."""
import hashlib
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys
import tarfile
import tempfile

PROJECT = Path(__file__).resolve().parent
REPOSITORY = "wwdititis/ForjaPlay"
REMOTE_URL = "https://github.com/" + REPOSITORY + ".git"
BRANCH = "main"


def fail(message):
    raise RuntimeError(message)


def cmd(*args, capture=False, check=True, env=None):
    return subprocess.run(args, cwd=PROJECT, check=check, env=env,
                          stdout=subprocess.PIPE if capture else None)


def out(*args, env=None):
    return cmd(*args, capture=True, env=env).stdout.decode().strip()


def git(*args, **kwargs):
    return cmd("git", *args, **kwargs)


def gitout(*args, **kwargs):
    return out("git", *args, **kwargs)


def check_path(name):
    p = PurePosixPath(name.lower())
    if (p.name in {"keystore.properties", "local.properties", ".netrc", ".npmrc",
                   "id_rsa", "id_ed25519", "id_dsa", "id_ecdsa"} or
            (p.name.startswith(".env") and p.name != ".env.example") or
            p.suffix in {".jks", ".keystore", ".p12", ".pfx", ".pem", ".key",
                         ".apk", ".aab", ".bak"} or
            any(part in {".git", "node_modules", ".gradle", "build"} or
                part.startswith("backup-") for part in p.parts)):
        fail("Arquivo não permitido no GitHub: " + name)


def check_content(name, data):
    # Defesa adicional para segredos comuns (não substitui a revisão humana).
    patterns = (
        rb"-----BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY-----",
        rb"gh[pousr]_[A-Za-z0-9]{20,}",
        rb"github_pat_[A-Za-z0-9_]{20,}",
        rb"(?im)^\s*(?:storePassword|keyPassword)\s*(?:=\s*)?['\"][^'\"\r\n]+['\"]",
    )
    if any(re.search(pattern, data) for pattern in patterns):
        fail("Possível credencial escrita diretamente no arquivo: " + name)


def verify_tree(tree, archive=None):
    entries = git("ls-tree", "-r", "-z", tree, capture=True).stdout.split(b"\0")
    members = None
    if archive is not None:
        members = {m.name.removeprefix("./"): m for m in archive.getmembers()}
    count = 0
    for entry in entries:
        if not entry:
            continue
        meta, rawname = entry.split(b"\t", 1)
        mode, kind, oid = meta.decode().split()
        name = os.fsdecode(rawname)
        check_path(name)
        if kind != "blob" or mode not in {"100644", "100755", "120000"}:
            fail("Tipo de arquivo não suportado para backup: " + name)
        data = git("cat-file", "blob", oid, capture=True).stdout
        check_content(name, data)
        if members is not None:
            m = members.get(name)
            if m is None:
                fail("Arquivo do Git ausente no backup desta versão: " + name)
            if mode == "120000":
                same = m.issym() and os.fsencode(m.linkname) == data
            else:
                same = (m.isfile() and bool(m.mode & 0o111) == (mode == "100755")
                        and archive.extractfile(m).read() == data)
            if not same:
                fail("Código diferente do backup desta versão: " + name)
        count += 1
    return count


def check_remote():
    urls = gitout("remote", "get-url", "--push", "--all", "origin").splitlines()
    if urls != [REMOTE_URL]:
        fail("O destino de envio não é o repositório esperado: " + REMOTE_URL)
    visibility = out("gh", "repo", "view", REPOSITORY, "--json", "visibility",
                     "--jq", ".visibility")
    if visibility != "PRIVATE":
        fail("O repositório não está privado. Envio cancelado.")


def remote_assets(tag):
    result = cmd("gh", "release", "view", tag, "--repo", REPOSITORY,
                 "--json", "assets", "--jq", ".assets[].name",
                 capture=True, check=False)
    if result.returncode:
        return None
    return set(result.stdout.decode().splitlines())


def sha256(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()


def main(version):
    if not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version):
        fail("Versão inválida.")
    tag = "v" + version
    backup = Path.home() / "Backups" / "ForjaPlay" / version
    apk = backup / "apk" / ("ForjaPlay-" + version + ".apk")
    source = backup / "codigo-fonte" / ("ForjaPlay-" + version + ".tar.gz")
    checksums = backup / "SHA256SUMS.txt"
    if not all(p.is_file() for p in (apk, source, checksums)):
        fail("Backup local incompleto: " + str(backup))

    print("\n=== BACKUP REMOTO OPCIONAL ===", flush=True)
    print("Destino: " + REPOSITORY + " (exigido: privado)", flush=True)
    print("Versão: " + version, flush=True)
    git("status", "--short")
    print("Serão enviados apenas o código versionado, o APK e seu SHA-256.", flush=True)
    try:
        confirm = input("Confirmar backup no GitHub? [s/N]: ").strip().lower()
    except EOFError:
        confirm = ""
    if confirm != "s":
        print("Envio não realizado. Backup local preservado.")
        return

    if Path(gitout("rev-parse", "--show-toplevel")).resolve() != PROJECT:
        fail("Este script precisa estar na raiz do repositório Forja Play.")
    if gitout("branch", "--show-current") != BRANCH:
        fail("Para publicar, utilize a branch main.")
    if git("diff", "--cached", "--quiet", check=False).returncode != 0:
        fail("Existem alterações já preparadas para commit. Revise-as antes de publicar.")
    check_remote()
    subprocess.run(["sha256sum", "-c", "--strict", checksums.name],
                   cwd=backup, check=True)

    # Não permitir que uma alteração local não revisada entre no histórico remoto.
    git("fetch", "--no-tags", "origin", "refs/heads/main:refs/remotes/origin/main")
    if git("merge-base", "--is-ancestor", "refs/remotes/origin/main", "HEAD",
           check=False).returncode:
        fail("A branch local está divergente ou atrás do GitHub. Nenhum envio efetuado.")
    for commit in gitout("rev-list", "refs/remotes/origin/main..HEAD").splitlines():
        verify_tree(commit)

    local_tag = git("show-ref", "--verify", "--quiet", "refs/tags/" + tag,
                    check=False).returncode == 0
    remote_tag = gitout("ls-remote", "--tags", "origin", "refs/tags/" + tag)
    if remote_tag and (not local_tag or remote_tag.split()[0] !=
                       gitout("rev-parse", "refs/tags/" + tag)):
        fail("Já existe uma tag remota diferente. Nenhuma tag será sobrescrita.")

    with tempfile.TemporaryDirectory(prefix="forjaplay-publicar-") as tmp:
        stage = Path(tmp)
        # Verificar caminhos antes de adicionar qualquer arquivo ao índice.
        candidates = git("ls-files", "--cached", "--others", "--exclude-standard",
                         "-z", capture=True).stdout
        for name in set(candidates.split(b"\0")) - {b""}:
            check_path(os.fsdecode(name))
        # Índice temporário: validar o candidato inteiro sem modificar o índice real.
        env = {**os.environ, "GIT_INDEX_FILE": str(stage / "index")}
        git("read-tree", "HEAD", env=env)
        git("add", "-A", "--", ".", env=env)
        tree = gitout("write-tree", env=env)
        with tarfile.open(source, "r:gz") as archive:
            count = verify_tree(tree, archive)
        print(f"{count} arquivos conferidos com o backup local do código-fonte.",
              flush=True)

        if local_tag:
            if (gitout("rev-parse", tag + "^{commit}") != gitout("rev-parse", "HEAD") or
                    gitout("rev-parse", "HEAD^{tree}") != tree):
                fail("A tag já existe, mas o projeto mudou. Não será movida.")
            print("Reutilizando a tag existente " + tag + ".", flush=True)
        else:
            if tree != gitout("rev-parse", "HEAD^{tree}"):
                git("add", "-A", "--", ".")
                if gitout("write-tree") != tree:
                    fail("O projeto mudou durante a preparação. Revise o índice.")
                git("commit", "-m", "Forja Play " + version + " - Versão estável")
            if gitout("rev-parse", "HEAD^{tree}") != tree:
                fail("O commit não corresponde ao código verificado.")
            git("tag", "-a", tag, "-m", "Release oficial " + version)

        # Confere novamente o destino antes de transmitir qualquer dado.
        check_remote()
        git("push", "--atomic", "origin", "refs/heads/" + BRANCH, "refs/tags/" + tag)
        pushed_tag = gitout("ls-remote", "--tags", "origin", "refs/tags/" + tag)
        if not pushed_tag or pushed_tag.split()[0] != gitout("rev-parse", "refs/tags/" + tag):
            fail("Não foi possível confirmar a tag remota.")

        checksum = stage / (apk.name + ".sha256")
        checksum.write_text(sha256(apk) + "  " + apk.name + "\n", encoding="utf-8")
        print("Enviando os arquivos da release...", flush=True)
        assets = remote_assets(tag)
        if assets is None:
            cmd("gh", "release", "create", tag, str(apk), str(checksum),
                "--repo", REPOSITORY, "--verify-tag", "--title",
                "Forja Play " + version, "--notes",
                "Backup oficial da versão " + version + ".")
        else:
            for asset in (apk, checksum):
                if asset.name not in assets:
                    cmd("gh", "release", "upload", tag, str(asset),
                        "--repo", REPOSITORY)
            print("Release existente reutilizada, sem sobrescrever arquivos.", flush=True)
        # O teste remoto compara o conteúdo baixado com os originais locais.
        downloaded = stage / "download"
        downloaded.mkdir()
        cmd("gh", "release", "download", tag, "--repo", REPOSITORY,
            "--pattern", apk.name + "*", "--dir", str(downloaded))
        remote_apk = downloaded / apk.name
        remote_sha = downloaded / checksum.name
        if (not remote_apk.is_file() or not remote_sha.is_file()
                or sha256(remote_apk) != sha256(apk)
                or remote_sha.read_bytes() != checksum.read_bytes()):
            fail("O APK ou checksum remoto difere do original. Não foi sobrescrito.")
        print("\nBACKUP REMOTO ÍNTEGRO", flush=True)
        print("https://github.com/" + REPOSITORY + "/releases/tag/" + tag, flush=True)


if __name__ == "__main__":
    try:
        if len(sys.argv) != 2:
            fail("Uso: python3 publish-github.py 1.0.2")
        main(sys.argv[1])
    except (OSError, RuntimeError, ValueError, tarfile.TarError,
            subprocess.CalledProcessError) as e:
        print("ERRO no backup remoto: " + str(e), file=sys.stderr)
        print("O backup local permanece válido. Não aumente a versão para tentar novamente.",
              file=sys.stderr)
        sys.exit(1)
