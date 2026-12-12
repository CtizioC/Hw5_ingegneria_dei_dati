package hw5.homework5.search_engine;

public class Articolo {

	String titolo;
	String abstractDoc;
	String contenuto;
	String id;

	public Articolo(String titolo, String abstractDoc, String contenuto, String id) {
		this.titolo = titolo;
		this.abstractDoc = abstractDoc;
		this.contenuto = contenuto;
		this.id = id;
	}

	@Override
	public String toString() {
		return "[titolo=" + titolo + ", id=" + id + "]";
	}

	// GETTERS E SETTERS

	public String getTitolo() {
		return titolo;
	}

	public void setTitolo(String titolo) {
		this.titolo = titolo;
	}

	public String getAbstract() {
		return abstractDoc;
	}

	public void setAbstract(String abstractDoc) {
		this.abstractDoc = abstractDoc;
	}

	public String getContenuto() {
		return contenuto;
	}

	public void setContenuto(String contenuto) {
		this.contenuto = contenuto;
	}

	public String getId() {
		return id;
	}

	public void setId(String id) {
		this.id = id;
	}

}
