"""Remove project-owned outputs without following symlinks or deleting fixtures.

Only the locations below are owned by cleanup. No model/build path settings are
accepted. Requires system Python 3 and Git, not the training environment/tools.
"""
import argparse
from contextlib import contextmanager
import os
from pathlib import Path
import stat
import subprocess


OUTPUT_TREES = (
    'artifacts', 'verification/vectors', 'src/test/resources/models',
    'generated', 'target', 'project/target', 'project/project', 'test_run_dir',
    'build', 'vivado/build', 'vivado/messages', '.bsp', '.bloop', '.metals',
)
CACHE_NAMES = {'__pycache__', '.pytest_cache', '.mypy_cache', '.ruff_cache', '.Xil'}
# Installed tools, datasets, IDE/user state and unrelated work are inputs.
PRESERVED_TREES = {'.git', '.venv', 'venv', 'env', 'data', 'node_modules',
                   '.idea', '.vscode', '.agents', '.codex', 'related_works'}
# Vivado writes these in its invocation directory even with explicit -log.
VIVADO_FILES = {'clockInfo.txt', 'tight_setup_hold_pins.txt',
                'vivado.log', 'vivado.jou', 'vivado.str', 'vivado_pid*.str',
                'vivado_*.backup.log', 'vivado_*.backup.jou', 'hs_err_pid*.log',
                'replay_pid*.log'}


def tracked_paths(root):
    """Fail closed outside a Git worktree; also supports linked worktrees."""
    # An inherited alternate index/worktree must not hide permanent fixtures.
    env = {key: value for key, value in os.environ.items() if not key.startswith('GIT_')}
    top = subprocess.check_output(['git', '-C', str(root), 'rev-parse', '--show-toplevel'],
                                  text=True, env=env).strip()
    if Path(top).resolve() != root:
        raise ValueError(f'Cleanup root must be the Git worktree root: {root}')
    names = subprocess.check_output(['git', '-C', str(root), 'ls-files', '--cached', '-z'], env=env)
    return {os.fsdecode(name) for name in names.split(b'\0') if name}


def preserve(relative, tracked):
    name = relative.name.lower()
    return (relative.as_posix() in tracked or name in {'.git', '.gitkeep'} or
            name == 'readme' or name.startswith('readme.'))


def validate_parents(root, relative):
    if relative.is_absolute() or not relative.parts or any(p in ('.', '..') for p in relative.parts):
        raise ValueError(f'Unsafe cleanup path: {relative}')
    parent = root
    for part in relative.parts[:-1]:
        parent = parent / part
        if parent.is_symlink():
            raise ValueError(f'Refusing cleanup through symlink parent: {parent}')
        if not parent.exists():
            break
        if not parent.is_dir():
            raise ValueError(f'Cleanup parent is not a directory: {parent}')


@contextmanager
def directory_fd(path, *, parent=None):
    # Directory descriptors keep every deletion anchored inside the worktree,
    # even if a directory is replaced by a symlink during cleanup (POSIX).
    fd = os.open(path, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=parent)
    try:
        yield fd
    finally:
        os.close(fd)


def remove_entry(parent, name, relative, tracked):
    if preserve(relative, tracked):
        return False
    try:
        info = os.stat(name, dir_fd=parent, follow_symlinks=False)
    except FileNotFoundError:
        return True
    if stat.S_ISDIR(info.st_mode):
        with directory_fd(name, parent=parent) as fd:
            with os.scandir(fd) as entries:
                names = sorted(entry.name for entry in entries)
            empty = True
            for child in names:
                empty = remove_entry(fd, child, relative / child, tracked) and empty
        if empty:
            os.rmdir(name, dir_fd=parent)
        return empty
    # Unlink a symlink itself; never inspect or traverse its target.
    os.unlink(name, dir_fd=parent)
    return True


def remove_path(root_fd, relative, tracked):
    def descend(fd, parts):
        if len(parts) == 1:
            remove_entry(fd, parts[0], relative, tracked)
        else:
            try:
                with directory_fd(parts[0], parent=fd) as child:
                    descend(child, parts[1:])
            except FileNotFoundError:
                pass
    descend(root_fd, relative.parts)


def output_paths(root, datasets=False):
    from fnmatch import fnmatchcase

    paths = {Path(p) for p in OUTPUT_TREES}
    if datasets:
        paths.add(Path('data'))
    # Walk only the project, never external symlinks, environments or datasets.
    # Output subtrees already in the plan need no second scan.
    def scan_error(error):
        raise error
    for base, dirs, files in os.walk(root, followlinks=False, onerror=scan_error):
        if 'pyvenv.cfg' in files:
            dirs.clear()
            continue
        relative = Path(base).relative_to(root)
        for name in list(dirs):
            path = relative / name
            if name in CACHE_NAMES:
                paths.add(path)
                dirs.remove(name)
            elif path in paths or name in PRESERVED_TREES or (root / path).is_symlink():
                dirs.remove(name)
        for name in files:
            # Old-style bytecode beside sources; no HDL/parameter suffix sweep.
            if name in CACHE_NAMES or name.endswith(('.pyc', '.pyo')):
                paths.add(relative / name)
            elif relative in (Path('.'), Path('vivado')) and any(fnmatchcase(name, p) for p in VIVADO_FILES):
                paths.add(relative / name)
    return sorted(paths)


def clean(root, *, datasets=False, preview=False):
    root = root.resolve()
    tracked = tracked_paths(root)
    paths = output_paths(root, datasets)
    # Preflight every parent before deleting anything. A leaf symlink is safe to
    # unlink; a symlink above an owned location is an invalid repository layout.
    for path in paths:
        validate_parents(root, path)
    with directory_fd(root) as fd:
        for path in paths:
            if os.path.lexists(root / path):
                print(f'{"Would remove" if preview else "Remove"}: {path} (preserve tracked files/READMEs)', flush=True)
                if not preview:
                    remove_path(fd, path, tracked)
    print('Cleanup preview complete.' if preview else 'Cleanup complete.', flush=True)


def clean_fpga(root, build_root):
    """Keep fpga-clean limited to one marked project; share deletion safety."""
    root = root.resolve()
    path = Path(build_root)
    if not build_root or '..' in path.parts:
        raise ValueError(f'Unsafe FPGA cleanup path: {build_root!r}')
    if path.is_absolute():
        path = path.relative_to(root)
    parts = path.parts
    if not ((len(parts) > 1 and parts[0] == 'build') or
            (len(parts) > 2 and parts[:2] == ('vivado', 'build'))):
        raise ValueError(f'Build root must be below build/ or vivado/build/: {path}')
    validate_parents(root, path)
    destination = root / path
    marker = destination / '.nn2hl-generated'
    if destination.is_symlink():
        raise ValueError(f'Refusing symlink build root: {path}')
    if destination.exists() and (marker.is_symlink() or not marker.is_file()):
        raise ValueError(f'Refusing cleanup of unmarked directory: {path}')
    tracked = tracked_paths(root)
    print(f'Remove selected FPGA build: {path} (preserve tracked files/READMEs)', flush=True)
    with directory_fd(root) as fd:
        remove_path(fd, path, tracked)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--datasets', action='store_true', help='also remove downloaded data (clean-all)')
    parser.add_argument('--preview', action='store_true', help='list existing outputs without deleting')
    args = parser.parse_args()
    clean(Path(__file__).resolve().parents[1], datasets=args.datasets, preview=args.preview)


if __name__ == '__main__':
    main()
