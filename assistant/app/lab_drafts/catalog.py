"""What a lab draft may use: the runtimes, PROJECT stacks and ENVIRONMENT images of contracts/labs/*.yaml.

The YAML files are outside this service's image, so they are copied here; the lab draft tests fail when they drift.
"""

import keyword
from dataclasses import dataclass


SCALARS = ("int", "long", "double", "bool", "string", "char")
ARRAYS = ("int[]", "long[]", "double[]", "bool[]", "string[]", "char[]", "int[][]", "string[][]", "char[][]")
STRUCTURES = ("ListNode", "TreeNode")
VALUE_TYPES = frozenset((*SCALARS, *ARRAYS, *STRUCTURES))

# one literal of each type, as the prompt shows it to the model
EXAMPLES = {
    "int": "9", "long": "3000000000", "double": "2.5", "bool": "true", "string": "\"abc\"", "char": "\"a\"",
    "int[]": "[2,7,11,15]", "long[]": "[1,3000000000]", "double[]": "[1.5,2]", "bool[]": "[true,false]",
    "string[]": "[\"B2\",\"B1\"]", "char[]": "[\"a\",\"b\"]", "int[][]": "[[480,540],[600,660]]",
    "string[][]": "[[\"a\",\"b\"],[\"c\"]]", "char[][]": "[[\"1\",\"0\"],[\"0\",\"1\"]]",
    "ListNode": "[1,2,3]", "TreeNode": "[3,9,20,null,null,15,7]",
}

_JS_WORDS = frozenset(
    "await break case catch class const continue debugger default delete do else enum export extends false finally for "
    "function if implements import in instanceof interface let new null package private protected public return static "
    "super switch this throw true try typeof var void while with yield arguments eval undefined".split())
_JAVA_WORDS = frozenset(
    "abstract assert boolean break byte case catch char class const continue default do double else enum extends final "
    "finally float for goto if implements import instanceof int interface long native new package private protected "
    "public return short static strictfp super switch synchronized this throw throws transient try void volatile while "
    "true false null var record".split())
_CPP_WORDS = frozenset(
    "alignas alignof and asm auto bool break case catch char class concept const consteval constexpr continue "
    "decltype default delete do double else enum explicit export extern false float for friend goto if inline int long "
    "mutable namespace new noexcept not nullptr operator or private protected public register requires return short "
    "signed sizeof static struct switch template this throw true try typedef typeid typename union unsigned using "
    "virtual void volatile while xor".split())


@dataclass(frozen=True)
class Runtime:
    id: str
    label: str
    # prefix of a line comment, which carries the BEGIN / END SOLUTION markers
    comment: str
    # how a FUNCTION-mode solution is shaped, shown to the model
    function_shape: str
    # how the catalog's types are spelled in this language, shown to the model
    type_names: str
    keywords: frozenset[str]
    function_capable: bool = True


RUNTIMES: dict[str, Runtime] = {r.id: r for r in (
    Runtime("python-3.12", "Python 3.12", "#",
            "class Solution:\n    def <functionName>(self, <name>: <type>, ...) -> <returnType>:\n        ...",
            "int=int, long=int, double=float, bool=bool, string=str, char=str, T[]=List[T], "
            "ListNode=Optional[ListNode], TreeNode=Optional[TreeNode]",
            frozenset(keyword.kwlist)),
    Runtime("node-22-js", "JavaScript (Node 22)", "//",
            "var <functionName> = function(<names>) {\n    ...\n};",
            "int, long, double=number, bool=boolean, string and char=string, T[]=array, ListNode, TreeNode",
            _JS_WORDS),
    Runtime("node-22-ts", "TypeScript 5", "//",
            "function <functionName>(<name>: <type>, ...): <returnType> {\n    ...\n}",
            "int, long, double=number, bool=boolean, string and char=string, T[]=T[], "
            "ListNode=ListNode | null, TreeNode=TreeNode | null",
            _JS_WORDS),
    Runtime("java-21", "Java 21", "//",
            "class Solution {\n    public <returnType> <functionName>(<type> <name>, ...) {\n        ...\n    }\n}",
            "int=int, long=long, double=double, bool=boolean, string=String, char=char, T[]=T[], "
            "ListNode=ListNode, TreeNode=TreeNode",
            _JAVA_WORDS),
    Runtime("cpp-gcc14", "C++20 (GCC 14)", "//",
            "class Solution {\npublic:\n    <returnType> <functionName>(<type> <name>, ...) {\n        ...\n    }\n};",
            "int=int, long=long long, double=double, bool=bool, string=string, char=char, T[]=vector<T> "
            "(vector and string parameters by reference), ListNode=ListNode*, TreeNode=TreeNode*",
            _CPP_WORDS),
    Runtime("postgres-16", "PostgreSQL 16", "--", "", "", frozenset(), function_capable=False),
)}


KINDS = ("CODE", "PROJECT", "ENVIRONMENT")

# cinx-lab-stacks.yaml limits
MAX_PROJECT_FILES = 100
MAX_FILE_BYTES = 256 * 1024
MAX_PROJECT_BYTES = 2 * 1024 * 1024


@dataclass(frozen=True)
class Stack:
    id: str
    label: str
    test_framework: str
    libraries: tuple[str, ...]
    # files the stack owns, with their content: shown to the model, never written by a draft
    stack_files: dict[str, str]
    # the template's other files with their roles, shown to the model as the expected layout
    layout: tuple[tuple[str, str], ...]
    # paths the test command picks up
    test_path: str


_VITEST = "vitest 3.2"
_PACKAGE_JSON = "package.json"
_PYTEST = "pytest 8.4"
_PYTEST_FILE = "pytest.ini"
_CONFTEST = "conftest.py"
_NODE_PACKAGE = '{ "type": "module", "private": true }\n'
_PYTEST_INI = "[pytest]\ntestpaths = tests\npythonpath = .\n"
_PY_TESTS = r"tests/(?:.*/)?(?:test_[^/]+|[^/]+_test)\.py"
_JAVA_TESTS = r"src/test/java/(?:.*/)?[^/]+Tests?\.java"

STACKS: dict[str, Stack] = {s.id: s for s in (
    Stack("web-static", "HTML · CSS · JavaScript", "Vitest + jsdom",
          (_VITEST, "jsdom 26", "@testing-library/dom 10"),
          {_PACKAGE_JSON: _NODE_PACKAGE,
           "vitest.config.js": 'export default { test: { environment: "jsdom", include: ["tests/**/*.test.js"] } };\n'},
          (("index.html", "EDITABLE"), ("style.css", "EDITABLE"), ("main.js", "EDITABLE"),
           ("tests/main.test.js", "VISIBLE_TEST")),
          r"tests/(?:.*/)?[^/]+\.test\.js"),
    Stack("react-vite", "React 19 · Vite · TypeScript", "Vitest + Testing Library",
          ("react 19.2", "react-dom 19.2", "typescript 5.9", _VITEST, "jsdom 26", "@testing-library/react 16",
           "@testing-library/user-event 14"),
          {_PACKAGE_JSON: _NODE_PACKAGE,
           "vite.config.ts": 'export default { test: { environment: "jsdom", include: ["tests/**/*.test.tsx"] } };\n',
           "tsconfig.json": '{ "compilerOptions": { "jsx": "react-jsx", "strict": true, "module": "ESNext", '
                            '"moduleResolution": "Bundler", "target": "ES2022" } }\n'},
          (("src/App.tsx", "READ_ONLY"), ("src/Counter.tsx", "EDITABLE"), ("tests/Counter.test.tsx", "VISIBLE_TEST")),
          r"tests/(?:.*/)?[^/]+\.test\.tsx"),
    Stack("node-api", "Node 22 · Express API", "Vitest + supertest",
          ("express 5.1", "fastify 5.4", "zod 4", _VITEST, "supertest 7.1"),
          {_PACKAGE_JSON: _NODE_PACKAGE,
           "vitest.config.js": 'export default { test: { include: ["tests/**/*.test.js"] } };\n'},
          (("src/app.js", "EDITABLE"), ("tests/app.test.js", "VISIBLE_TEST")),
          r"tests/(?:.*/)?[^/]+\.test\.js"),
    Stack("python-pytest", "Python 3.12 · pytest", "pytest", (_PYTEST,),
          {_PYTEST_FILE: _PYTEST_INI, _CONFTEST: ""},
          (("solution/stack.py", "EDITABLE"), ("tests/test_stack.py", "VISIBLE_TEST")), _PY_TESTS),
    Stack("python-fastapi", "Python 3.12 · FastAPI", "pytest + httpx (TestClient)",
          ("fastapi 0.116", "pydantic 2.11", "httpx 0.28", _PYTEST),
          {_PYTEST_FILE: _PYTEST_INI, _CONFTEST: ""},
          (("app/main.py", "EDITABLE"), ("tests/test_main.py", "VISIBLE_TEST")), _PY_TESTS),
    Stack("java-maven", "Java 21 · Maven", "JUnit 5 (Maven Surefire)", ("junit-jupiter 5.13", "assertj 3.27"),
          {"pom.xml": "<!-- generated by the runner image: groupId lab, artifactId project, JUnit 5 and AssertJ, Java 21 -->\n"},
          (("src/main/java/lab/Calculator.java", "EDITABLE"),
           ("src/test/java/lab/CalculatorTest.java", "VISIBLE_TEST")), _JAVA_TESTS),
    Stack("java-spring-boot", "Java 21 · Spring Boot 3.5", "JUnit 5 + Spring Boot Test",
          ("spring-boot-starter-web 3.5", "spring-boot-starter-validation 3.5", "spring-boot-starter-data-jpa 3.5",
           "h2 2.3", "spring-boot-starter-test 3.5"),
          {"pom.xml": "<!-- generated by the runner image: Spring Boot 3.5 parent, web, validation, data-jpa, h2, test; Java 21 -->\n",
           "src/main/resources/application.properties": "spring.main.banner-mode=off\nspring.jpa.open-in-view=false\n"},
          (("src/main/java/lab/LabApplication.java", "READ_ONLY"), ("src/main/java/lab/HealthController.java", "EDITABLE"),
           ("src/test/java/lab/HealthControllerTest.java", "VISIBLE_TEST")), _JAVA_TESTS),
    Stack("sql-postgres", "PostgreSQL 16 · pytest", "pytest + psycopg (fixture `db`)",
          ("postgresql 16", _PYTEST, "psycopg 3.2"),
          {_PYTEST_FILE: "[pytest]\ntestpaths = tests\n",
           _CONFTEST: "# provided by the image: fixtures `db` (a cursor in a rolled-back transaction) and `query(path)`\n"},
          (("schema.sql", "READ_ONLY"), ("seed.sql", "READ_ONLY"), ("queries/top_books.sql", "EDITABLE"),
           ("tests/test_top_books.py", "VISIBLE_TEST")), _PY_TESTS),
)}


# cinx-lab-environments.yaml: the STANDARD recipe allow-lists and limits
PACKAGES = (
    "curl", "wget", "httpie", "netcat-openbsd", "dnsutils", "iproute2", "iputils-ping", "traceroute", "socat",
    "openssl", "sqlite3", "postgresql-client", "mariadb-client", "redis-tools", "make", "gcc", "g++", "cmake",
    "python3-venv", "python3-pip", "golang-go", "ruby", "php-cli", "shellcheck", "jq", "yq", "tree", "ripgrep",
    "fd-find", "bat", "tmux", "rsync", "unzip", "zip", "git-lfs", "vim", "nano", "apache2-utils", "nodejs", "htop",
    "lsof", "sysstat", "procps", "logrotate",
)


@dataclass(frozen=True)
class Service:
    id: str
    label: str
    # paths a learner may edit when the recipe allows it
    editable: tuple[str, ...]
    ports: tuple[int, ...]
    # the images that offer it; empty means every image
    images: tuple[str, ...] = ()


SERVICES: dict[str, Service] = {s.id: s for s in (
    Service("nginx", "nginx",
            ("/etc/nginx/sites-available", "/etc/nginx/sites-enabled", "/etc/nginx/conf.d", "/var/www/html"), (80, 443)),
    Service("apache2", "Apache HTTP Server",
            ("/etc/apache2/sites-available", "/etc/apache2/sites-enabled", "/etc/apache2/conf-available",
             "/var/www/html"), (80,)),
    Service("redis", "Redis", ("/etc/redis/redis.conf",), (6379,)),
    Service("postgresql", "PostgreSQL 16",
            ("/etc/postgresql/16/main/postgresql.conf", "/etc/postgresql/16/main/pg_hba.conf"), (5432,),
            ("ubuntu-postgres",)),
    Service("mariadb", "MariaDB", ("/etc/mysql/mariadb.conf.d",), (3306,)),
    Service("memcached", "Memcached", ("/etc/memcached.conf",), (11211,)),
    Service("rabbitmq", "RabbitMQ", ("/etc/rabbitmq",), (5672, 15672)),
    Service("mosquitto", "Mosquitto (MQTT)", ("/etc/mosquitto/conf.d",), (1883,)),
)}

# image id -> label and what is installed
IMAGES: dict[str, tuple[str, str]] = {
    "ubuntu-base": ("Ubuntu 24.04", "bash, git, curl, wget, vim, nano, build-essential, sudo"),
    "ubuntu-node": ("Ubuntu 24.04 · Node 22", "bash, git, curl, vim, nano, build-essential, sudo, Node 22, pnpm"),
    "ubuntu-python": ("Ubuntu 24.04 · Python 3.12",
                      "bash, git, curl, vim, nano, build-essential, sudo, Python 3.12, pip, venv"),
    "ubuntu-java": ("Ubuntu 24.04 · Java 21", "bash, git, curl, vim, nano, build-essential, sudo, JDK 21, Maven"),
    "ubuntu-postgres": ("Ubuntu 24.04 · PostgreSQL 16",
                        "bash, git, curl, vim, nano, build-essential, sudo, PostgreSQL 16, psql"),
}

MAX_PACKAGES = 30
MAX_RECIPE_FILES = 50
MAX_RECIPE_FILE_BYTES = 256 * 1024
MAX_LEARNER_SCRIPT_BYTES = 32 * 1024
MAX_APP_COMMAND_CHARS = 500
MAX_SCRIPT_BYTES = 32 * 1024
MAX_STEPS = 20
WORK_DIR = "/home/learner/lab"
