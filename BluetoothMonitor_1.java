import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class BluetoothMonitor extends JFrame {
    static class Device {
        final String name;
        final String mac;
        final boolean connected;
        String ip = "";

        Device(String name, String mac, boolean connected) {
            this.name = name;
            this.mac = mac;
            this.connected = connected;
        }
    }

    private static final Color GREEN = new Color(0x2ECC71);
    private static final Color RED = new Color(0xE74C3C);

    private static final Pattern IPV4 = Pattern.compile(
            "^((25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1?\\d?\\d)$");

    private final DefaultListModel<Device> model = new DefaultListModel<>();
    private final JList<Device> list = new JList<>(model);
    private final JLabel statusLabel = new JLabel("Carregando...");
    private final JButton refreshButton = new JButton("Atualizar agora");
    private final JToggleButton autoToggle = new JToggleButton();
    private final JButton sendButton = new JButton("Enviar arquivo .txt...");
    private final JButton ipButton = new JButton("Definir IP...");
    private final JButton fichasButton = new JButton("Buscar fichas (IP)");
    private final Properties ips = new Properties();
    private final javax.swing.Timer autoTimer = new javax.swing.Timer(5000, e -> refresh(true));

    private volatile boolean loading = false;
    private volatile boolean sending = false;
    private volatile boolean searching = false;

    private static final long FICHAS_INTERVAL_MS = 60_000;
    private volatile long lastFichasRun = 0;

    public BluetoothMonitor() {
        super("Dispositivos Bluetooth Pareados");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(940, 580);
        setLocationRelativeTo(null);

        JLabel title = new JLabel("Dispositivos pareados");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 18f));
        JPanel titlePanel = new JPanel(new BorderLayout());
        titlePanel.setBorder(new EmptyBorder(12, 14, 4, 14));
        titlePanel.add(title, BorderLayout.WEST);

        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        toolbar.setBorder(new EmptyBorder(0, 6, 4, 6));
        toolbar.add(refreshButton);
        toolbar.add(autoToggle);
        toolbar.add(sendButton);
        toolbar.add(ipButton);
        toolbar.add(fichasButton);

        JPanel header = new JPanel(new BorderLayout());
        header.add(titlePanel, BorderLayout.NORTH);
        header.add(toolbar, BorderLayout.SOUTH);

        list.setCellRenderer(new DeviceRenderer());
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setFixedCellHeight(62);
        list.addListSelectionListener(e -> updateButtons());
        JScrollPane scroll = new JScrollPane(list);
        scroll.setBorder(BorderFactory.createMatteBorder(1, 0, 1, 0, Color.LIGHT_GRAY));

        JPanel legend = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 6));
        legend.add(new Dot(GREEN));
        legend.add(new JLabel("Conectado"));
        legend.add(new Dot(RED));
        legend.add(new JLabel("Desconectado"));

        JPanel footer = new JPanel(new BorderLayout());
        footer.setBorder(new EmptyBorder(0, 4, 4, 14));
        footer.add(legend, BorderLayout.WEST);
        footer.add(statusLabel, BorderLayout.EAST);

        setLayout(new BorderLayout());
        add(header, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
        add(footer, BorderLayout.SOUTH);

        refreshButton.addActionListener(e -> refresh());
        autoToggle.addActionListener(e -> applyAutoRefreshState());
        sendButton.addActionListener(e -> chooseAndSendFile());
        ipButton.addActionListener(e -> chooseIp());
        fichasButton.addActionListener(e -> searchFichas());

        autoToggle.setSelected(true);
        applyAutoRefreshState();
        loadIps();
        updateButtons();
        refresh();
    }

    private void applyAutoRefreshState() {
        if (autoToggle.isSelected()) {
            autoToggle.setText("Atualização automática: LIGADA");
            autoTimer.start();
        } else {
            autoToggle.setText("Atualização automática: DESLIGADA");
            autoTimer.stop();
        }
    }

    private void updateButtons() {
        boolean hasSel = list.getSelectedValue() != null;
        refreshButton.setEnabled(!loading && !sending);
        sendButton.setEnabled(!sending && !searching && hasSel);
        ipButton.setEnabled(hasSel);
        fichasButton.setEnabled(!sending && !searching && hasSel);
    }

    private void refresh() {
        refresh(false);
    }

    private void refresh(final boolean auto) {
        if (loading || sending)
            return;
        loading = true;
        updateButtons();
        statusLabel.setText("Atualizando...");

        final Device selected = list.getSelectedValue();
        final String selectedMac = selected == null ? null : selected.mac;

        new SwingWorker<List<Device>, Void>() {
            String error = null;

            @Override
            protected List<Device> doInBackground() {
                try {
                    return BluetoothScanner.listPairedDevices();
                } catch (Exception ex) {
                    error = ex.getMessage();
                    return new ArrayList<>();
                }
            }

            @Override
            protected void done() {
                try {
                    List<Device> devices = get();
                    boolean ipsAlterados = false;
                    model.clear();
                    for (Device d : devices) {
                        d.ip = ips.getProperty(d.mac, "");

                        if (auto && d.ip.isEmpty()) {
                            try {
                                d.ip = ipDoMac(d.mac);
                                ips.setProperty(d.mac, d.ip);
                                ipsAlterados = true;
                            } catch (IllegalArgumentException ignored) {
                            }
                        }
                        model.addElement(d);
                    }
                    if (ipsAlterados)
                        saveIps();

                    if (selectedMac != null) {
                        for (int i = 0; i < model.size(); i++) {
                            if (model.get(i).mac.equals(selectedMac)) {
                                list.setSelectedIndex(i);
                                break;
                            }
                        }
                    }

                    if (error != null) {
                        statusLabel.setText("Erro: " + error);
                    } else {
                        long on = devices.stream().filter(d -> d.connected).count();
                        statusLabel.setText(devices.size() + " pareado(s), " + on + " conectado(s)");
                    }

                    if (auto && error == null)
                        autoSearchFichas(devices);
                } catch (Exception ex) {
                    statusLabel.setText("Erro: " + ex.getMessage());
                } finally {
                    loading = false;
                    updateButtons();
                }
            }
        }.execute();
    }

    private void chooseAndSendFile() {
        final Device device = list.getSelectedValue();
        if (device == null) {
            JOptionPane.showMessageDialog(this, "Selecione um dispositivo na lista primeiro.",
                    "Nenhum dispositivo selecionado", JOptionPane.WARNING_MESSAGE);
            return;
        }

        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Escolha o arquivo .txt para enviar");
        chooser.setAcceptAllFileFilterUsed(false);
        chooser.setFileFilter(new FileNameExtensionFilter("Arquivos de texto (*.txt)", "txt"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION)
            return;

        final File file = chooser.getSelectedFile();
        if (file == null || !file.isFile() || !file.getName().toLowerCase().endsWith(".txt")) {
            JOptionPane.showMessageDialog(this, "Escolha um arquivo com a extensão .txt.",
                    "Arquivo inválido", JOptionPane.WARNING_MESSAGE);
            return;
        }

        final String sendName;
        if (device.ip.isEmpty()) {
            int keep = JOptionPane.showConfirmDialog(this,
                    "O dispositivo \"" + device.name + "\" não tem IP definido.\n\n"
                            + "Deseja enviar com o nome original (\"" + file.getName() + "\")?\n"
                            + "(Para renomear automaticamente, clique em \"Não\" e use \"Definir IP...\".)",
                    "Sem IP definido", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (keep != JOptionPane.YES_OPTION)
                return;
            sendName = file.getName();
        } else {
            sendName = device.ip + ".txt";
        }

        int ok = JOptionPane.showConfirmDialog(this,
                "Enviar \"" + file.getName() + "\" para \"" + device.name + "\"?\n"
                        + "O arquivo será enviado com o nome \"" + sendName + "\".\n\n"
                        + "O aparelho precisa estar ligado, por perto e aceitar o recebimento do arquivo.\n"
                        + "Depois do envio, a conexão será encerrada.",
                "Confirmar envio", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (ok != JOptionPane.OK_OPTION)
            return;

        sending = true;
        updateButtons();
        statusLabel.setText("Conectando a " + device.name + " (aceite no aparelho, se pedir)...");

        new SwingWorker<String, Void>() {
            String error = null;

            @Override
            protected String doInBackground() {
                try {
                    return BluetoothSender.send(device, file, sendName);
                } catch (Exception ex) {
                    error = (ex.getMessage() == null) ? ex.toString() : ex.getMessage();
                    return null;
                }
            }

            @Override
            protected void done() {
                sending = false;
                updateButtons();
                if (error != null) {
                    statusLabel.setText("Falha no envio");
                    JOptionPane.showMessageDialog(BluetoothMonitor.this, error,
                            "Erro no envio", JOptionPane.ERROR_MESSAGE);
                } else {
                    String msg;
                    try {
                        msg = get();
                    } catch (Exception ex) {
                        msg = "Envio concluído.";
                    }
                    statusLabel.setText("Arquivo enviado");
                    JOptionPane.showMessageDialog(BluetoothMonitor.this, msg,
                            "Envio concluído", JOptionPane.INFORMATION_MESSAGE);
                }
                refresh();
            }
        }.execute();
    }

    private static File baseDir() {
        return new File(System.getProperty("user.dir"));
    }

    private File ipsFile() {
        return new File(baseDir(), "ips.properties");
    }

    private void loadIps() {
        try (InputStream in = new FileInputStream(ipsFile())) {
            ips.load(in);
        } catch (IOException ignored) {
        }
    }

    private void saveIps() {
        try (OutputStream out = new FileOutputStream(ipsFile())) {
            ips.store(out, "IP por MAC");
        } catch (IOException e) {
            statusLabel.setText("Erro ao salvar IP: " + e.getMessage());
        }
    }

    private void chooseIp() {
        Device d = list.getSelectedValue();
        if (d == null)
            return;

        final String novoIp;
        try {
            novoIp = ipDoMac(d.mac);
        } catch (IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(),
                    "Erro ao gerar IP", JOptionPane.ERROR_MESSAGE);
            return;
        }

        String[] opcoes = { "Definir IP", "Remover IP", "Cancelar" };
        int escolha = JOptionPane.showOptionDialog(this,
                "Dispositivo: " + d.name + "\n"
                        + "MAC: " + d.mac + "\n"
                        + "IP atual: " + (d.ip.isEmpty() ? "(nenhum)" : d.ip) + "\n\n"
                        + "IP gerado a partir do MAC: " + novoIp,
                "Definir IP", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE,
                null, opcoes, opcoes[0]);

        if (escolha == 0) {
            ips.setProperty(d.mac, novoIp);
            d.ip = novoIp;
        } else if (escolha == 1) {
            ips.remove(d.mac);
            d.ip = "";
        } else {
            return;
        }
        saveIps();
        list.repaint();
    }

    private static String ipDoMac(String mac) {
        List<String> partes = Arrays.asList(mac.trim().split("[:-]"));
        List<Integer> bytes = hexParaInteiros8Bits(partes);

        if (bytes.size() < 4)
            throw new IllegalArgumentException("MAC inválido: " + mac);

        List<Integer> ult = bytes.subList(bytes.size() - 4, bytes.size());
        return ult.get(0) + "." + ult.get(1) + "." + ult.get(2) + "." + ult.get(3);
    }

    private static List<Integer> hexParaInteiros8Bits(List<String> hexList) {
        StringBuilder bits = new StringBuilder();

        for (String hex : hexList) {
            String limpo = hex.trim().replaceFirst("^(0x|0X|#)", "");
            for (char c : limpo.toCharArray()) {
                int digito = Character.digit(c, 16);
                if (digito == -1)
                    throw new IllegalArgumentException("Caractere hexadecimal inválido: " + c);
                String bin = Integer.toBinaryString(digito);
                bits.append("0".repeat(4 - bin.length())).append(bin);
            }
        }

        List<Integer> resultado = new ArrayList<>();
        for (int i = 0; i + 8 <= bits.length(); i += 8) {
            resultado.add(Integer.parseInt(bits.substring(i, i + 8), 2));
        }
        return resultado;
    }

    private void autoSearchFichas(List<Device> devices) {
        if (searching || sending)
            return;
        if (System.currentTimeMillis() - lastFichasRun < FICHAS_INTERVAL_MS)
            return;

        final Set<String> ipsBusca = new LinkedHashSet<>();
        for (Device d : devices)
            if (!d.ip.isEmpty())
                ipsBusca.add(d.ip);
        if (ipsBusca.isEmpty())
            return;

        final Path dest = new File(baseDir(), "Fichas").toPath();
        searching = true;
        updateButtons();
        statusLabel.setText("Buscando fichas automaticamente...");

        new SwingWorker<List<Path>, Void>() {
            String error = null;

            @Override
            protected List<Path> doInBackground() {
                try {
                    return FichaFinder.findAndMove(ipsBusca, dest);
                } catch (Exception ex) {
                    error = ex.getMessage() == null ? ex.toString() : ex.getMessage();
                    return new ArrayList<>();
                }
            }

            @Override
            protected void done() {
                searching = false;
                lastFichasRun = System.currentTimeMillis();
                updateButtons();
                if (error != null) {
                    statusLabel.setText("Falha na busca automática: " + error);
                    return;
                }
                try {
                    int n = get().size();
                    statusLabel.setText(n > 0
                            ? n + " ficha(s) movida(s) automaticamente"
                            : "Busca automática concluída: nenhuma ficha nova");
                } catch (Exception ex) {
                    statusLabel.setText("Erro: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void searchFichas() {
        final Device d = list.getSelectedValue();
        if (d == null)
            return;
        if (d.ip.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Defina o IP deste dispositivo primeiro.",
                    "Sem IP", JOptionPane.WARNING_MESSAGE);
            return;
        }
        final String ip = d.ip;
        final Path dest = new File(baseDir(), "Fichas").toPath();

        int ok = JOptionPane.showConfirmDialog(this,
                "Procurar em TODOS os discos por \"" + ip + ".txt\" (e variações como \"" + ip
                        + "_123.txt\") e MOVER os arquivos encontrados para:\n"
                        + dest.toAbsolutePath() + "\n\nA busca pode demorar. Continuar?",
                "Confirmar busca", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (ok != JOptionPane.OK_OPTION)
            return;

        searching = true;
        updateButtons();
        statusLabel.setText("Procurando fichas de " + ip + " no computador...");

        new SwingWorker<List<Path>, Void>() {
            String error = null;

            @Override
            protected List<Path> doInBackground() {
                try {
                    return FichaFinder.findAndMove(ip, dest);
                } catch (Exception ex) {
                    error = ex.getMessage() == null ? ex.toString() : ex.getMessage();
                    return new ArrayList<>();
                }
            }

            @Override
            protected void done() {
                searching = false;
                updateButtons();
                if (error != null) {
                    statusLabel.setText("Falha na busca");
                    JOptionPane.showMessageDialog(BluetoothMonitor.this, error,
                            "Erro na busca", JOptionPane.ERROR_MESSAGE);
                    return;
                }
                try {
                    List<Path> moved = get();
                    statusLabel.setText(moved.size() + " ficha(s) movida(s)");
                    StringBuilder sb = new StringBuilder();
                    if (moved.isEmpty()) {
                        sb.append("Nenhuma ficha do IP \"").append(ip).append("\" foi encontrada.");
                    } else {
                        sb.append(moved.size()).append(" arquivo(s) movido(s) para:\n")
                                .append(dest.toAbsolutePath());
                    }
                    JOptionPane.showMessageDialog(BluetoothMonitor.this, sb.toString(),
                            "Busca concluída", JOptionPane.INFORMATION_MESSAGE);
                } catch (Exception ex) {
                    statusLabel.setText("Erro: " + ex.getMessage());
                }
            }
        }.execute();
    }

    static class Dot extends JComponent {
        private final Color color;

        Dot(Color color) {
            this.color = color;
            setPreferredSize(new Dimension(18, 18));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int d = Math.min(getWidth(), getHeight()) - 2;
            int x = (getWidth() - d) / 2, y = (getHeight() - d) / 2;
            g2.setColor(color);
            g2.fillOval(x, y, d, d);
            g2.setColor(color.darker());
            g2.drawOval(x, y, d, d);
            g2.dispose();
        }
    }

    static class DeviceRenderer implements ListCellRenderer<Device> {
        @Override
        public Component getListCellRendererComponent(JList<? extends Device> list, Device d,
                int index, boolean selected, boolean focus) {
            JPanel row = new JPanel(new BorderLayout(12, 0));
            row.setBorder(new EmptyBorder(8, 14, 8, 14));
            row.setBackground(selected ? list.getSelectionBackground() : list.getBackground());

            Dot dot = new Dot(d.connected ? GREEN : RED);
            dot.setPreferredSize(new Dimension(22, 22));
            JPanel dotWrap = new JPanel(new GridBagLayout());
            dotWrap.setOpaque(false);
            dotWrap.add(dot);

            JLabel name = new JLabel(d.name);
            name.setFont(name.getFont().deriveFont(Font.BOLD, 14f));
            JLabel mac = new JLabel(d.mac
                    + (d.ip.isEmpty() ? "" : "  •  IP " + d.ip)
                    + "  •  " + (d.connected ? "Conectado" : "Desconectado"));
            mac.setFont(mac.getFont().deriveFont(Font.PLAIN, 11f));
            if (selected) {
                name.setForeground(list.getSelectionForeground());
                mac.setForeground(list.getSelectionForeground());
            } else {
                mac.setForeground(Color.GRAY);
            }

            JPanel text = new JPanel(new GridLayout(2, 1));
            text.setOpaque(false);
            text.add(name);
            text.add(mac);

            row.add(dotWrap, BorderLayout.WEST);
            row.add(text, BorderLayout.CENTER);
            return row;
        }
    }

    static class ProcResult {
        final int exitCode;
        final String output;

        ProcResult(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }
    }

    static ProcResult execute(long timeoutSec, Map<String, String> env, String... cmd) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        if (env != null)
            pb.environment().putAll(env);

        final Process proc;
        try {
            proc = pb.start();
        } catch (IOException e) {
            throw new IOException("não foi possível executar '" + cmd[0] + "'");
        }

        Thread killer = new Thread(() -> {
            try {
                if (!proc.waitFor(timeoutSec, TimeUnit.SECONDS))
                    proc.destroyForcibly();
            } catch (InterruptedException ignored) {
            }
        });
        killer.setDaemon(true);
        killer.start();

        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null)
                sb.append(line).append('\n');
        }
        int code;
        try {
            code = proc.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            code = -1;
        }
        return new ProcResult(code, sb.toString());
    }

    static String encodePowerShell(String[] scriptLines) {
        return Base64.getEncoder()
                .encodeToString(String.join("\n", scriptLines).getBytes(StandardCharsets.UTF_16LE));
    }

    static String formatMac(String raw) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i += 2) {
            if (i > 0)
                sb.append(':');
            sb.append(raw, i, i + 2);
        }
        return sb.toString().toUpperCase();
    }

    static class BluetoothScanner {
        static List<Device> listPairedDevices() throws Exception {
            String os = System.getProperty("os.name").toLowerCase();
            List<Device> result;
            if (os.contains("win"))
                result = scanWindows();
            else if (os.contains("mac"))
                result = scanMac();
            else
                result = scanLinux();

            result.sort(Comparator.comparing((Device d) -> !d.connected)
                    .thenComparing(d -> d.name.toLowerCase()));
            return result;
        }

        private static String run(String... cmd) throws Exception {
            return execute(30, null, cmd).output;
        }

        private static List<Device> scanWindows() throws Exception {
            String[] script = {
                    "[Console]::OutputEncoding=[System.Text.Encoding]::UTF8",
                    "$ErrorActionPreference='SilentlyContinue'",
                    "Add-Type -AssemblyName System.Runtime.WindowsRuntime",
                    "$null=[Windows.Devices.Enumeration.DeviceInformation,Windows.Devices.Enumeration,ContentType=WindowsRuntime]",
                    "$null=[Windows.Devices.Bluetooth.BluetoothDevice,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]",
                    "$null=[Windows.Devices.Bluetooth.BluetoothLEDevice,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]",
                    "$asTask=([System.WindowsRuntimeSystemExtensions].GetMethods()|Where-Object{$_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'})[0]",
                    "function Await($op,$type){$t=$asTask.MakeGenericMethod($type).Invoke($null,@($op));$t.Wait(-1)|Out-Null;$t.Result}",
                    "$sels=@(@([Windows.Devices.Bluetooth.BluetoothDevice]::GetDeviceSelectorFromPairingState($true),'C'),@([Windows.Devices.Bluetooth.BluetoothLEDevice]::GetDeviceSelectorFromPairingState($true),'L'))",
                    "foreach($s in $sels){",
                    " $col=Await ([Windows.Devices.Enumeration.DeviceInformation]::FindAllAsync($s[0])) ([Windows.Devices.Enumeration.DeviceInformationCollection])",
                    " foreach($d in $col){",
                    "  if($s[1] -eq 'C'){$bd=Await ([Windows.Devices.Bluetooth.BluetoothDevice]::FromIdAsync($d.Id)) ([Windows.Devices.Bluetooth.BluetoothDevice])}",
                    "  else{$bd=Await ([Windows.Devices.Bluetooth.BluetoothLEDevice]::FromIdAsync($d.Id)) ([Windows.Devices.Bluetooth.BluetoothLEDevice])}",
                    "  if($bd){('{0}|{1:X12}|{2}' -f $bd.Name,$bd.BluetoothAddress,$bd.ConnectionStatus);$bd.Dispose()}",
                    " }",
                    "}"
            };
            String out = run("powershell", "-NoProfile", "-NonInteractive",
                    "-EncodedCommand", encodePowerShell(script));

            Pattern linePat = Pattern.compile("^(.*)\\|([0-9A-Fa-f]{12})\\|(\\w+)$");
            Map<String, Device> map = new LinkedHashMap<>();
            for (String line : out.split("\\R")) {
                Matcher m = linePat.matcher(line.trim());
                if (!m.find())
                    continue;
                String mac = formatMac(m.group(2));
                String name = m.group(1).trim().isEmpty() ? "(sem nome)" : m.group(1).trim();
                boolean conn = m.group(3).equalsIgnoreCase("Connected");
                Device old = map.get(mac);
                if (old == null) {
                    map.put(mac, new Device(name, mac, conn));
                } else if (conn && !old.connected) {
                    map.put(mac, new Device(old.name, mac, true));
                }
            }
            if (map.isEmpty())
                return scanWindowsPnp();
            return new ArrayList<>(map.values());
        }

        private static List<Device> scanWindowsPnp() throws Exception {
            String ps = "[Console]::OutputEncoding=[System.Text.Encoding]::UTF8;"
                    + "Get-PnpDevice -Class Bluetooth -ErrorAction SilentlyContinue | "
                    + "Where-Object { $_.InstanceId -match '^BTH(ENUM|LE)\\\\' } | "
                    + "ForEach-Object { "
                    + "$c = (Get-PnpDeviceProperty -InstanceId $_.InstanceId "
                    + "-KeyName '{83DA6326-97A6-4088-9453-A1923F573B29} 15' -ErrorAction SilentlyContinue).Data; "
                    + "\"$($_.FriendlyName)|$($_.InstanceId)|$c\" }";

            String out = run("powershell", "-NoProfile", "-NonInteractive", "-Command", ps);
            Pattern macP = Pattern.compile("DEV_([0-9A-Fa-f]{12})|&([0-9A-Fa-f]{12})_C");
            Map<String, Device> map = new LinkedHashMap<>();

            for (String line : out.split("\\R")) {
                String[] p = line.trim().split("\\|");
                if (p.length < 2)
                    continue;
                Matcher m = macP.matcher(p[1]);
                if (!m.find())
                    continue;
                String mac = formatMac(m.group(1) != null ? m.group(1) : m.group(2));
                if (mac.equals("00:00:00:00:00:00"))
                    continue;
                boolean conn = p.length >= 3 && p[2].trim().equalsIgnoreCase("True");

                boolean isDev = p[1].contains("\\DEV_");
                String name = (isDev && !p[0].trim().isEmpty()) ? p[0].trim() : "Dispositivo " + mac;

                Device old = map.get(mac);
                boolean oldNamed = old != null && !old.name.startsWith("Dispositivo ");
                boolean newNamed = !name.startsWith("Dispositivo ");
                boolean connAny = conn || (old != null && old.connected);
                if (old == null || (newNamed && !oldNamed) || connAny != old.connected) {
                    String finalName = (newNamed || !oldNamed) ? name : old.name;
                    map.put(mac, new Device(finalName, mac, connAny));
                }
            }
            return new ArrayList<>(map.values());
        }

        private static List<Device> scanLinux() throws Exception {
            String out = run("bluetoothctl", "devices", "Paired");
            if (out.trim().isEmpty() || out.toLowerCase().contains("invalid")) {
                out = run("bluetoothctl", "paired-devices");
            }
            Pattern p = Pattern.compile("Device\\s+([0-9A-Fa-f:]{17})\\s*(.*)");
            List<Device> list = new ArrayList<>();
            for (String line : out.split("\\R")) {
                Matcher m = p.matcher(line.trim());
                if (!m.find())
                    continue;
                String mac = m.group(1).toUpperCase();
                String name = m.group(2).trim().isEmpty() ? "(sem nome)" : m.group(2).trim();
                String info = run("bluetoothctl", "info", mac);
                boolean conn = info.contains("Connected: yes");
                list.add(new Device(name, mac, conn));
            }
            return list;
        }

        private static List<Device> scanMac() throws Exception {
            String out = run("system_profiler", "SPBluetoothDataType");
            List<Device> list = new ArrayList<>();
            Boolean connected = null;
            int sectionIndent = -1;
            String pendingName = null;

            for (String raw : out.split("\\R")) {
                String t = raw.trim();
                int indent = raw.length() - raw.stripLeading().length();

                if (t.equals("Connected:")) {
                    connected = true;
                    sectionIndent = indent;
                    continue;
                }
                if (t.equals("Not Connected:")) {
                    connected = false;
                    sectionIndent = indent;
                    continue;
                }
                if (connected == null)
                    continue;

                if (t.endsWith(":") && indent == sectionIndent + 4) {
                    pendingName = t.substring(0, t.length() - 1);
                } else if (t.startsWith("Address:") && pendingName != null) {
                    String mac = t.substring(8).trim().replace('-', ':').toUpperCase();
                    list.add(new Device(pendingName, mac, connected));
                    pendingName = null;
                }
            }
            return list;
        }
    }

    static class BluetoothSender {
        static String send(Device d, File file, String sendName) throws Exception {
            String os = System.getProperty("os.name").toLowerCase();
            if (os.contains("win"))
                return sendWindows(d, file, sendName);
            if (os.contains("mac")) {
                throw new Exception("O envio de arquivos não é suportado no macOS por este programa.");
            }
            return sendLinux(d, file, sendName);
        }

        private static String sendWindows(Device d, File file, String sendName) throws Exception {
            String[] script = {
                    "[Console]::OutputEncoding=[System.Text.Encoding]::UTF8",
                    "$ErrorActionPreference='Stop'",
                    "Add-Type -AssemblyName System.Runtime.WindowsRuntime",
                    "$null=[Windows.Devices.Bluetooth.BluetoothDevice,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]",
                    "$null=[Windows.Devices.Bluetooth.BluetoothCacheMode,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]",
                    "$null=[Windows.Devices.Bluetooth.Rfcomm.RfcommServiceId,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]",
                    "$null=[Windows.Devices.Bluetooth.Rfcomm.RfcommDeviceServicesResult,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]",
                    "$null=[Windows.Networking.Sockets.StreamSocket,Windows.Networking,ContentType=WindowsRuntime]",
                    "$null=[Windows.Networking.Sockets.SocketProtectionLevel,Windows.Networking,ContentType=WindowsRuntime]",
                    "$null=[Windows.Storage.Streams.IInputStream,Windows.Storage.Streams,ContentType=WindowsRuntime]",
                    "$null=[Windows.Storage.Streams.IOutputStream,Windows.Storage.Streams,ContentType=WindowsRuntime]",
                    "$m=[System.WindowsRuntimeSystemExtensions].GetMethods()",
                    "$asOp=($m|Where-Object{$_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'})[0]",
                    "$asAct=($m|Where-Object{$_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncAction'})[0]",
                    "function Await($op,$type){$t=$asOp.MakeGenericMethod($type).Invoke($null,@($op));if(-not $t.Wait(60000)){throw 'tempo esgotado'};$t.Result}",
                    "function AwaitAct($op){$t=$asAct.Invoke($null,@($op));if(-not $t.Wait(60000)){throw 'tempo esgotado'}}",
                    "function ReadN($s,$n){$b=New-Object byte[] $n;$o=0;while($o -lt $n){$r=$s.Read($b,$o,$n-$o);if($r -le 0){throw 'o dispositivo encerrou a conexao'};$o+=$r};,$b}",
                    "function BE16($v){,[byte[]]((($v -shr 8) -band 255),($v -band 255))}",
                    "function SendPkt($p){$outs.Write($p,0,$p.Length);$outs.Flush()}",
                    "function Resp{$h=ReadN $ins 3;$len=[int]$h[1]*256+[int]$h[2];$rest=[byte[]]@();if($len -gt 3){$rest=ReadN $ins ($len-3)};@{op=[int]$h[0];data=$rest}}",
                    "$sock=$null;$bd=$null;$outs=$null",
                    "try{",
                    " $file=$env:BT_FILE;$addr=[Convert]::ToUInt64($env:BT_MAC.Replace(':',''),16)",
                    " $bd=Await ([Windows.Devices.Bluetooth.BluetoothDevice]::FromBluetoothAddressAsync($addr)) ([Windows.Devices.Bluetooth.BluetoothDevice])",
                    " if(-not $bd){throw 'dispositivo nao encontrado'}",
                    " $res=Await ($bd.GetRfcommServicesForIdAsync([Windows.Devices.Bluetooth.Rfcomm.RfcommServiceId]::ObexObjectPush,[Windows.Devices.Bluetooth.BluetoothCacheMode]::Uncached)) ([Windows.Devices.Bluetooth.Rfcomm.RfcommDeviceServicesResult])",
                    " if($res.Services.Count -eq 0){throw 'o dispositivo nao oferece o servico de recebimento de arquivos (OBEX). Verifique se ele esta ligado, por perto e com o Bluetooth ativo.'}",
                    " $svc=$res.Services[0]",
                    " $sock=[Windows.Networking.Sockets.StreamSocket]::new()",
                    " AwaitAct ($sock.ConnectAsync($svc.ConnectionHostName,$svc.ConnectionServiceName,[Windows.Networking.Sockets.SocketProtectionLevel]::BluetoothEncryptionAllowNullAuthentication))",
                    " $asRead=([System.IO.WindowsRuntimeStreamExtensions].GetMethods()|Where-Object{$_.Name -eq 'AsStreamForRead' -and $_.GetParameters().Count -eq 1})[0]",
                    " $asWrite=([System.IO.WindowsRuntimeStreamExtensions].GetMethods()|Where-Object{$_.Name -eq 'AsStreamForWrite' -and $_.GetParameters().Count -eq 1})[0]",
                    " $ins=$asRead.Invoke($null,@($sock.InputStream))",
                    " $outs=$asWrite.Invoke($null,@($sock.OutputStream))",
                    " SendPkt ([byte[]](0x80,0x00,0x07,0x10,0x00,0x20,0x00))",
                    " $r=Resp",
                    " if($r.op -ne 0xA0){throw ('conexao OBEX recusada (codigo 0x{0:X2})' -f $r.op)}",
                    " if($r.data.Length -ge 4){$max=[Math]::Min(8192,[int]$r.data[2]*256+[int]$r.data[3])}else{$max=255}",
                    " if($max -lt 255){$max=255}",
                    " $bytes=[System.IO.File]::ReadAllBytes($file);$size=$bytes.Length",
                    " $name=$env:BT_NAME",
                    " $nb=[System.Text.Encoding]::BigEndianUnicode.GetBytes($name+[char]0)",
                    " $nameHdr=New-Object 'System.Collections.Generic.List[byte]'",
                    " $nameHdr.Add([byte]0x01);$nameHdr.AddRange([byte[]](BE16 (3+$nb.Length)));$nameHdr.AddRange([byte[]]$nb)",
                    " $lenHdr=[byte[]](0xC3,(($size -shr 24) -band 255),(($size -shr 16) -band 255),(($size -shr 8) -band 255),($size -band 255))",
                    " $pos=0;$first=$true",
                    " while($true){",
                    "  $hdr=New-Object 'System.Collections.Generic.List[byte]'",
                    "  if($first){$hdr.AddRange($nameHdr.ToArray());$hdr.AddRange($lenHdr)}",
                    "  $room=$max-3-$hdr.Count-3",
                    "  $n=[Math]::Min($room,$size-$pos)",
                    "  $final=(($pos+$n) -ge $size)",
                    "  if($final){$hdr.Add([byte]0x49)}else{$hdr.Add([byte]0x48)}",
                    "  $hdr.AddRange([byte[]](BE16 (3+$n)))",
                    "  if($n -gt 0){$chunk=New-Object byte[] $n;[Array]::Copy($bytes,$pos,$chunk,0,$n);$hdr.AddRange($chunk)}",
                    "  $pkt=New-Object 'System.Collections.Generic.List[byte]'",
                    "  if($final){$pkt.Add([byte]0x82)}else{$pkt.Add([byte]0x02)}",
                    "  $pkt.AddRange([byte[]](BE16 (3+$hdr.Count)))",
                    "  $pkt.AddRange($hdr.ToArray())",
                    "  SendPkt $pkt.ToArray()",
                    "  $r=Resp",
                    "  $pos+=$n;$first=$false",
                    "  if($final){if($r.op -ne 0xA0){throw ('envio recusado pelo dispositivo (codigo 0x{0:X2})' -f $r.op)};break}",
                    "  if($r.op -ne 0x90){throw ('envio recusado pelo dispositivo (codigo 0x{0:X2})' -f $r.op)}",
                    " }",
                    " 'OK'",
                    "}catch{",
                    " $e=$_.Exception;while($e.InnerException){$e=$e.InnerException}",
                    " 'ERRO: '+$e.Message",
                    "}finally{",
                    " try{if($outs){SendPkt ([byte[]](0x81,0x00,0x03));$null=Resp}}catch{}",
                    " try{if($sock){$sock.Dispose()}}catch{}",
                    " try{if($bd){$bd.Dispose()}}catch{}",
                    "}"
            };

            Map<String, String> env = new HashMap<>();
            env.put("BT_MAC", d.mac);
            env.put("BT_FILE", file.getAbsolutePath());
            env.put("BT_NAME", sendName);

            ProcResult r = execute(150, env, "powershell", "-NoProfile", "-NonInteractive",
                    "-EncodedCommand", encodePowerShell(script));

            String error = null;
            boolean ok = false;
            for (String line : r.output.split("\\R")) {
                String t = line.trim();
                if (t.equals("OK"))
                    ok = true;
                else if (t.startsWith("ERRO:"))
                    error = t.substring(5).trim();
            }
            if (ok) {
                return "O arquivo foi enviado para \"" + d.name + "\" com o nome \"" + sendName
                        + "\" e a conexão foi encerrada.";
            }
            if (error != null)
                throw new Exception(error);
            throw new Exception("Tempo esgotado ou sem resposta do dispositivo. "
                    + "Confirme se ele está ligado, por perto e se aceitou o recebimento do arquivo.");
        }

        private static String sendLinux(Device d, File file, String sendName) throws Exception {
            Path tmpDir = null;
            try {
                ProcResult c = execute(40, null, "bluetoothctl", "connect", d.mac);
                String co = c.output.toLowerCase();
                if (co.contains("failed to connect") || (!co.contains("connection successful") && c.exitCode != 0)) {
                    throw new Exception("Não foi possível conectar ao dispositivo:\n" + c.output.trim());
                }

                tmpDir = Files.createTempDirectory("btsend");
                Path renamed = tmpDir.resolve(sendName);
                Files.copy(file.toPath(), renamed, StandardCopyOption.REPLACE_EXISTING);

                ProcResult s;
                try {
                    s = execute(150, null, "bluetooth-sendto", "--device=" + d.mac, renamed.toString());
                } catch (IOException e) {
                    throw new Exception("O comando 'bluetooth-sendto' não foi encontrado. "
                            + "Instale o pacote gnome-bluetooth (ou bluez-obexd) e tente de novo.");
                }
                if (s.exitCode != 0) {
                    throw new Exception("O envio falhou ou foi recusado pelo dispositivo.\n" + s.output.trim());
                }
                return "O arquivo foi enviado para \"" + d.name + "\" com o nome \"" + sendName
                        + "\" e a conexão foi encerrada.";
            } finally {
                try {
                    execute(20, null, "bluetoothctl", "disconnect", d.mac);
                } catch (Exception ignored) {
                }
                if (tmpDir != null) {
                    try {
                        Files.deleteIfExists(tmpDir.resolve(sendName));
                        Files.deleteIfExists(tmpDir);
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    static class FichaFinder {
        private static final Set<String> SKIP_ROOT = new HashSet<>(Arrays.asList(
                "windows", "program files", "program files (x86)", "programdata",
                "system volume information", "proc", "sys", "dev", "run", "boot",
                "bin", "sbin", "lib", "lib64", "usr", "etc", "var", "snap",
                "system", "library", "private", "cores"));

        private static final Set<String> SKIP_ANY = new HashSet<>(Arrays.asList(
                "$recycle.bin", "appdata", ".git"));

        static List<Path> findAndMove(String ip, Path dest) throws IOException {
            return findAndMove(Collections.singleton(ip), dest);
        }

        private static String ipDoNomeFicha(String fileName) {
            String n = fileName.toLowerCase();
            if (!n.endsWith(".txt"))
                return "";
            n = n.substring(0, n.length() - 4);
            int us = n.indexOf('_');
            if (us >= 0)
                n = n.substring(0, us);
            return n;
        }

        static List<Path> findAndMove(Collection<String> ips, Path dest) throws IOException {
            Files.createDirectories(dest);
            final Set<String> targets = new HashSet<>();
            for (String ip : ips)
                targets.add(ip.toLowerCase());
            final Path destAbs = dest.toAbsolutePath().normalize();
            final List<Path> moved = new ArrayList<>();

            for (File rootFile : File.listRoots()) {
                final Path root = rootFile.toPath();
                Files.walkFileTree(root, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE,
                        new SimpleFileVisitor<Path>() {
                            @Override
                            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                                if (dir.toAbsolutePath().normalize().equals(destAbs))
                                    return FileVisitResult.SKIP_SUBTREE;
                                Path fn = dir.getFileName();
                                if (fn != null) {
                                    String n = fn.toString().toLowerCase();
                                    if (SKIP_ANY.contains(n))
                                        return FileVisitResult.SKIP_SUBTREE;
                                    if (root.equals(dir.getParent()) && SKIP_ROOT.contains(n))
                                        return FileVisitResult.SKIP_SUBTREE;
                                }
                                return FileVisitResult.CONTINUE;
                            }

                            @Override
                            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                                Path fn = file.getFileName();
                                if ((attrs.isRegularFile() || attrs.isOther()) && fn != null
                                        && targets.contains(ipDoNomeFicha(fn.toString()))) {
                                    try {
                                        Path to = uniqueTarget(destAbs, fn.toString());
                                        Files.move(file, to);
                                        moved.add(to);
                                    } catch (IOException ignored) {
                                    }
                                }
                                return FileVisitResult.CONTINUE;
                            }

                            @Override
                            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                                return FileVisitResult.CONTINUE;
                            }
                        });
            }
            return moved;
        }

        private static Path uniqueTarget(Path dir, String name) {
            Path p = dir.resolve(name);
            String base = name.substring(0, name.length() - 4);
            int i = 1;
            while (Files.exists(p)) {
                p = dir.resolve(base + "_" + (i++) + ".txt");
            }
            return p;
        }
    }

    public static void main(String[] args) {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
        }
        SwingUtilities.invokeLater(() -> new BluetoothMonitor().setVisible(true));
    }
}
