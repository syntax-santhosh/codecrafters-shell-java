import java.io.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

public class Main {
    static Map<Integer, Process> jobs = new LinkedHashMap<>();
    static Map<Integer, String> jobCommands = new LinkedHashMap<>();
    static int jobCounter = 1;
    static List<String> BUILTINS = Arrays.asList("echo", "exit", "type", "pwd", "cd", "jobs");

    static int getNextJobId() {
        int id = 1;
        while (jobs.containsKey(id)) id++;
        if (id >= jobCounter) jobCounter = id + 1;
        return id;
    }

    public static void main(String[] args) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
        while (true) {
            reapAndPrint();
            System.out.print("$ ");
            System.out.flush();
            String line = reader.readLine();
            if (line == null) break;
            line = line.trim();
            if (line.isEmpty()) continue;

            if (line.contains("|")) {
                handlePipeline(line);
                continue;
            }

            boolean background = false;
            if (line.endsWith("&")) {
                background = true;
                line = line.substring(0, line.length() - 1).trim();
            }

            List<String> tokens = parseTokens(line);
            if (tokens.isEmpty()) continue;

            List<String> cleanTokens = new ArrayList<>();
            String stdoutFile = null;
            String stderrFile = null;
            boolean appendStdout = false;
            boolean appendStderr = false;

            for (int i = 0; i < tokens.size(); i++) {
                String t = tokens.get(i);
                if (t.equals(">") || t.equals("1>")) {
                    stdoutFile = tokens.get(++i);
                } else if (t.equals(">>") || t.equals("1>>")) {
                    stdoutFile = tokens.get(++i);
                    appendStdout = true;
                } else if (t.equals("2>")) {
                    stderrFile = tokens.get(++i);
                } else if (t.equals("2>>")) {
                    stderrFile = tokens.get(++i);
                    appendStderr = true;
                } else {
                    cleanTokens.add(t);
                }
            }

            if (cleanTokens.isEmpty()) continue;
            String cmd = cleanTokens.get(0);

            PrintStream outStream = System.out;
            PrintStream errStream = System.err;
            if (stdoutFile != null) {
                outStream = new PrintStream(new FileOutputStream(stdoutFile, appendStdout));
            }
            if (stderrFile != null) {
                errStream = new PrintStream(new FileOutputStream(stderrFile, appendStderr));
            }

            if (cmd.equals("exit")) {
                int code = cleanTokens.size() > 1 ? Integer.parseInt(cleanTokens.get(1)) : 0;
                System.exit(code);
            } else if (cmd.equals("echo")) {
                String out = String.join(" ", cleanTokens.subList(1, cleanTokens.size()));
                outStream.println(out);
            } else if (cmd.equals("pwd")) {
                outStream.println(System.getProperty("user.dir"));
            } else if (cmd.equals("cd")) {
                String path = cleanTokens.size() > 1 ? cleanTokens.get(1) : "~";
                if (path.equals("~")) {
                    path = System.getenv("HOME");
                    if (path == null) path = System.getProperty("user.home");
                }
                File dir = new File(path);
                if (!dir.isAbsolute()) dir = new File(System.getProperty("user.dir"), path);
                if (dir.exists() && dir.isDirectory()) {
                    System.setProperty("user.dir", dir.getCanonicalPath());
                } else {
                    errStream.println("cd: " + path + ": No such file or directory");
                }
            } else if (cmd.equals("type")) {
                String target = cleanTokens.size() > 1 ? cleanTokens.get(1) : "";
                if (BUILTINS.contains(target)) {
                    outStream.println(target + " is a shell builtin");
                } else {
                    String found = findInPath(target);
                    if (found != null) outStream.println(target + " is " + found);
                    else errStream.println(target + ": not found");
                }
            } else if (cmd.equals("jobs")) {
                List<Integer> keys = new ArrayList<>(jobs.keySet());
                List<Integer> toRemove = new ArrayList<>();
                for (int i = 0; i < keys.size(); i++) {
                    int jid = keys.get(i);
                    Process p = jobs.get(jid);
                    try { p.waitFor(300, TimeUnit.MILLISECONDS); } catch (Exception e) {}
                    String marker;
                    if (i == keys.size() - 1) marker = "+";
                    else if (i == keys.size() - 2) marker = "-";
                    else marker = " ";
                    boolean alive = p.isAlive();
                    String status = alive ? "Running" : "Done";
                    String command = jobCommands.getOrDefault(jid, "");
                    String ampersand = alive ? " &" : "";
                    outStream.println("[" + jid + "]" + marker + "  " + status + "                 " + command + ampersand);
                    if (!alive) toRemove.add(jid);
                }
                for (int jid : toRemove) {
                    jobs.remove(jid);
                    jobCommands.remove(jid);
                }
            } else {
                String execPath = findInPath(cmd);
                if (execPath == null) {
                    errStream.println(cmd + ": command not found");
                } else {
                    ProcessBuilder pb = new ProcessBuilder(cleanTokens);
                    pb.directory(new File(System.getProperty("user.dir")));
                    if (stdoutFile != null) {
                        pb.redirectOutput(appendStdout ?
                            ProcessBuilder.Redirect.appendTo(new File(stdoutFile)) :
                            ProcessBuilder.Redirect.to(new File(stdoutFile)));
                    } else {
                        pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                    }
                    if (stderrFile != null) {
                        pb.redirectError(appendStderr ?
                            ProcessBuilder.Redirect.appendTo(new File(stderrFile)) :
                            ProcessBuilder.Redirect.to(new File(stderrFile)));
                    } else {
                        pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                    }
                    if (background) {
                        Process p = pb.start();
                        int jid = getNextJobId();
                        jobs.put(jid, p);
                        jobCommands.put(jid, String.join(" ", cleanTokens));
                        System.out.println("[" + jid + "] " + p.pid());
                    } else {
                        Process p = pb.start();
                        if (stdoutFile == null) {
                            new Thread(() -> {
                                try { p.getInputStream().transferTo(System.out); } catch (Exception e) {}
                            }).start();
                        }
                        p.waitFor();
                    }
                }
            }

            if (outStream != System.out) outStream.close();
            if (errStream != System.err) errStream.close();
        }
    }

    static void reapAndPrint() {
        try { Thread.sleep(100); } catch (Exception e) {}
        List<Integer> keys = new ArrayList<>(jobs.keySet());
        for (Integer jid : keys) {
            Process p = jobs.get(jid);
            if (!p.isAlive()) {
                String command = jobCommands.getOrDefault(jid, "");
                System.out.println("[" + jid + "]+  Done                 " + command);
                jobs.remove(jid);
                jobCommands.remove(jid);
            }
        }
    }

    static void handlePipeline(String line) throws Exception {
        String[] parts = line.split("\\|");
        List<List<String>> allTokens = new ArrayList<>();
        for (String part : parts) {
            List<String> tokens = parseTokens(part.trim());
            if (!tokens.isEmpty()) allTokens.add(tokens);
        }
        if (allTokens.isEmpty()) return;

        // Check if any segment is a builtin
        boolean hasBuiltin = false;
        for (List<String> t : allTokens) {
            if (BUILTINS.contains(t.get(0))) { hasBuiltin = true; break; }
        }

        if (!hasBuiltin) {
            // All external — use startPipeline
            List<ProcessBuilder> builders = new ArrayList<>();
            for (List<String> tokens : allTokens) {
                ProcessBuilder pb = new ProcessBuilder(tokens);
                pb.directory(new File(System.getProperty("user.dir")));
                builders.add(pb);
            }
            List<Process> processes = ProcessBuilder.startPipeline(builders);
            Process last = processes.get(processes.size() - 1);
            new Thread(() -> {
                try { last.getInputStream().transferTo(System.out); } catch (Exception e) {}
            }).start();
            for (Process p : processes) p.waitFor();
        } else {
            // Has builtins — chain manually with pipes
            PipedInputStream prevIn = null;
            List<Thread> threads = new ArrayList<>();

            for (int i = 0; i < allTokens.size(); i++) {
                List<String> tokens = allTokens.get(i);
                boolean isLast = (i == allTokens.size() - 1);
                String cmd = tokens.get(0);

                PipedOutputStream pipeOut = isLast ? null : new PipedOutputStream();
                PipedInputStream nextIn = isLast ? null : new PipedInputStream(pipeOut);

                PrintStream out = isLast ? System.out : new PrintStream(pipeOut);
                InputStream in = prevIn;

                if (BUILTINS.contains(cmd)) {
                    final List<String> t = tokens;
                    final PrintStream o = out;
                    Thread th = new Thread(() -> {
                        try {
                            runBuiltin(t, o);
                            o.flush();
                            if (!isLast) pipeOut.close();
                        } catch (Exception e) {}
                    });
                    threads.add(th);
                    th.start();
                } else {
                    ProcessBuilder pb = new ProcessBuilder(tokens);
                    pb.directory(new File(System.getProperty("user.dir")));
                    if (in != null) pb.redirectInput(ProcessBuilder.Redirect.PIPE);
                    if (!isLast) pb.redirectOutput(ProcessBuilder.Redirect.PIPE);
                    else pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                    pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                    Process p = pb.start();

                    if (in != null) {
                        InputStream fin = in;
                        new Thread(() -> {
                            try {
                                fin.transferTo(p.getOutputStream());
                                p.getOutputStream().close();
                            } catch (Exception e) {}
                        }).start();
                    }
                    if (!isLast) {
                        new Thread(() -> {
                            try {
                                p.getInputStream().transferTo(pipeOut);
                                pipeOut.close();
                            } catch (Exception e) {}
                        }).start();
                    }
                    p.waitFor();
                }

                prevIn = nextIn;
            }
            for (Thread th : threads) th.join();
        }
    }

    static void runBuiltin(List<String> tokens, PrintStream out) {
        String cmd = tokens.get(0);
        if (cmd.equals("echo")) {
            out.println(String.join(" ", tokens.subList(1, tokens.size())));
        } else if (cmd.equals("pwd")) {
            out.println(System.getProperty("user.dir"));
        } else if (cmd.equals("type")) {
            String target = tokens.size() > 1 ? tokens.get(1) : "";
            if (BUILTINS.contains(target)) {
                out.println(target + " is a shell builtin");
            } else {
                String found = findInPath(target);
                if (found != null) out.println(target + " is " + found);
                else out.println(target + ": not found");
            }
        }
    }

    static void reapFinishedJobs() {
        jobs.entrySet().removeIf(e -> !e.getValue().isAlive());
    }

    static List<String> parseTokens(String line) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inSingle = false, inDouble = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && !inSingle) {
                if (i + 1 < line.length()) {
                    current.append(line.charAt(++i));
                }
            } else if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (c == ' ' && !inSingle && !inDouble) {
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(c);
            }
        }
        if (current.length() > 0) tokens.add(current.toString());
        return tokens;
    }

    static String findInPath(String cmd) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) return null;
        for (String dir : pathEnv.split(":")) {
            File f = new File(dir, cmd);
            if (f.exists() && f.canExecute()) return f.getAbsolutePath();
        }
        return null;
    }
}