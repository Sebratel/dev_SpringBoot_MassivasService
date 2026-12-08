package br.com.sebratel.massivas.repository.afetados;

import br.com.sebratel.massivas.enums.ClientType;
import br.com.sebratel.massivas.model.entity.AffectedUsersEntity;
import br.com.sebratel.massivas.repository.afetados.impl.UsuarioAfetadoJPARepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Roda o soft delete de assignment_clients contra um banco de verdade (H2 em modo MariaDB):
 * linha removida nao pode aparecer em nenhuma leitura do gateway, senao o cliente continua
 * sendo tratado como afetado (e notificado) depois de a massiva ser encerrada.
 */
@DataJpaTest
@ContextConfiguration(classes = UsuarioAfetadoSoftDeleteRepositoryTest.TestConfig.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.ANY, connection = org.springframework.boot.jdbc.EmbeddedDatabaseConnection.H2)
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.url=jdbc:h2:mem:afetados;MODE=MariaDB;DB_CLOSE_DELAY=-1"
})
@Transactional
class UsuarioAfetadoSoftDeleteRepositoryTest {

    @Configuration
    @EnableAutoConfiguration
    @EntityScan("br.com.sebratel.massivas.model.entity")
    @EnableJpaRepositories(basePackageClasses = UsuarioAfetadoJPARepository.class)
    static class TestConfig {
    }

    private static final LocalDateTime FUTURE = LocalDateTime.now().plusHours(3);

    @Autowired
    UsuarioAfetadoJPARepository repository;
    @Autowired
    EntityManager em;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void seed() {
        repository.saveAll(List.of(
                user("ppp-a", 100L, 1L),
                user("ppp-b", 100L, 2L),
                user("ppp-c", 200L, 3L)));
        em.flush();
        em.clear();
    }

    @Test
    void softDelete_marcaSoOProtocoloEMantemALinhaNoBanco() {
        Integer rows = repository.softDeleteByProtocol(100L, LocalDateTime.now(), "israel");
        em.clear();

        assertThat(rows).isEqualTo(2);
        // a linha NAO foi apagada fisicamente
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM assignment_clients", Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM assignment_clients WHERE protocol_id = 100 AND deleted_at IS NOT NULL AND deleted_by = 'israel'",
                Integer.class)).isEqualTo(2);
    }

    @Test
    void leiturasNaoEnxergamLinhasRemovidas() {
        repository.softDeleteByProtocol(100L, LocalDateTime.now(), "israel");
        em.clear();

        assertThat(repository.findByProtocol(100L)).isEmpty();
        assertThat(repository.findByPppoe("ppp-a")).isEmpty();
        assertThat(repository.findByContractId(1L)).isEmpty();
        assertThat(repository.findFirstByContractId(2L)).isEmpty();
        assertThat(repository.findAll()).extracting(AffectedUsersEntity::getProtocol).containsExactly(200L);
        // protocolo nao removido continua visivel
        assertThat(repository.findByPppoe("ppp-c")).isPresent();
    }

    @Test
    void alterarEstimativaNaoRessuscitaNemTocaLinhaRemovida() {
        repository.softDeleteByProtocol(100L, LocalDateTime.now(), "israel");
        LocalDateTime novaData = LocalDateTime.now().plusDays(2).withNano(0);

        Integer rows = repository.updateUsersByProtocol(100L, novaData);

        assertThat(rows).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM assignment_clients WHERE protocol_id = 100 AND finish_date = ?",
                Integer.class, novaData)).isZero();
    }

    @Test
    void softDeleteRepetidoNaoSobrescreveQuemRemoveuNemQuando() {
        repository.softDeleteByProtocol(100L, LocalDateTime.now().minusDays(1), "primeiro");

        Integer segunda = repository.softDeleteByProtocol(100L, LocalDateTime.now(), "segundo");

        assertThat(segunda).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM assignment_clients WHERE deleted_by = 'segundo'", Integer.class)).isZero();
    }

    @Test
    void protocoloReabertoComMesmoNumeroNaoMisturaComOsRemovidos() {
        repository.softDeleteByProtocol(100L, LocalDateTime.now(), "israel");
        repository.saveAll(List.of(user("ppp-a", 100L, 1L)));
        em.flush();
        em.clear();

        assertThat(repository.findByProtocol(100L)).hasSize(1);
        assertThat(repository.findByPppoe("ppp-a")).isPresent();
    }

    private AffectedUsersEntity user(String pppoe, Long protocol, Long contractId) {
        AffectedUsersEntity e = new AffectedUsersEntity();
        e.setPppoe(pppoe);
        e.setProtocol(protocol);
        e.setReason("teste");
        e.setClientType(ClientType.NORMAL);
        e.setContractId(contractId);
        e.setFinishDate(FUTURE);
        e.setCreated(LocalDateTime.now());
        e.setCreatedBy("teste");
        return e;
    }
}
